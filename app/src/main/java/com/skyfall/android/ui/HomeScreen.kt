package com.skyfall.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skyfall.android.brain.ProviderCatalog
import com.skyfall.android.core.ActionLogEntry
import com.skyfall.android.core.AgentPhase
import com.skyfall.android.core.AgentUiState
import com.skyfall.android.core.ServiceBridge
import com.skyfall.android.data.SkyfallSettings
import com.skyfall.android.ui.theme.SkyfallThemeTokens
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    uiState: AgentUiState,
    settings: SkyfallSettings,
    accessibilityEnabled: Boolean,
    micGranted: Boolean,
    onOpenRestrictedSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onEnableDemoMode: () -> Unit,
    onOpenProvidersTab: () -> Unit,
    onToggleGuideMode: (Boolean) -> Unit,
    onToggleDynamicPill: (Boolean) -> Unit,
    onSubmitCommand: (String) -> Unit,
    onClearLogs: () -> Unit,
    onStartVoice: () -> Unit,
    onCancelVoice: () -> Unit,
    onStopAll: () -> Unit,
    onConfirmDecision: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = SkyfallThemeTokens.palette
    val activePreset = remember(settings.presetId, settings.provider, settings.baseUrl) {
        ProviderCatalog.findPreset(settings.presetId, settings.provider, settings.baseUrl)
    }
    val hasBrain = when (settings.provider) {
        SkyfallSettings.PROVIDER_DEMO -> true
        SkyfallSettings.PROVIDER_OPENAI_COMPAT ->
            settings.baseUrl.isNotBlank() && (!activePreset.requiresKey || settings.apiKey.isNotBlank())
        else -> settings.apiKey.isNotBlank()
    }
    val setupReady = accessibilityEnabled && micGranted && hasBrain

    var setupExpanded by rememberSaveable { mutableStateOf(!setupReady) }
    var commandText by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(setupReady) {
        setupExpanded = !setupReady
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(p.canvas)
            .statusBarsPadding(),
    ) {
        // Minimal 56dp header
        ConsoleHeaderBar(
            setupReady = setupReady,
            setupExpanded = setupExpanded,
            dynamicPillEnabled = settings.dynamicPillEnabled,
            onToggleSetup = { setupExpanded = !setupExpanded },
            onToggleDynamicPill = { onToggleDynamicPill(!settings.dynamicPillEnabled) },
        )

        // Collapsible setup notice only when incomplete or toggled
        AnimatedVisibility(visible = !setupReady || setupExpanded) {
            SetupBanner(
                setupReady = setupReady,
                accessibilityEnabled = accessibilityEnabled,
                micGranted = micGranted,
                hasBrain = hasBrain,
                onOpenRestrictedSettings = onOpenRestrictedSettings,
                onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                onRequestMicPermission = onRequestMicPermission,
                onOpenProvidersTab = onOpenProvidersTab,
                onEnableDemoMode = onEnableDemoMode,
            )
        }

        // Main center feed / empty state
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (uiState.logs.isEmpty()) {
                ConsoleEmptyState(
                    providerLabel = activePreset.name,
                    modelLabel = if (settings.provider == SkyfallSettings.PROVIDER_DEMO) {
                        "Local router + scripted"
                    } else {
                        settings.model.ifBlank { "No model" }
                    },
                    shortcuts = settings.customShortcuts,
                    onOpenProvidersTab = onOpenProvidersTab,
                    onRunShortcut = onSubmitCommand,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Activity (${uiState.logs.size})",
                                style = MaterialTheme.typography.titleSmall,
                                color = p.textPrimary,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                if (uiState.lastLatencyLabel.isNotBlank() && uiState.lastLatencyLabel != "—") {
                                    Text(
                                        text = uiState.lastLatencyLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = p.textMuted,
                                    )
                                }
                                Text(
                                    text = "Clear",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = p.textSecondary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(onClick = onClearLogs)
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }

                    items(uiState.logs.asReversed(), key = { it.id }) { entry ->
                        ActivityFeedRow(entry = entry)
                    }
                }
            }
        }

        // Thumb-first bottom command dock
        CommandDock(
            uiState = uiState,
            settings = settings,
            commandText = commandText,
            onCommandTextChange = { commandText = it },
            onSubmit = {
                val trimmed = commandText.trim()
                if (trimmed.isNotEmpty()) {
                    commandText = ""
                    onSubmitCommand(trimmed)
                }
            },
            onToggleGuideMode = onToggleGuideMode,
            onStartVoice = onStartVoice,
            onCancelVoice = onCancelVoice,
            onStopAll = onStopAll,
            onConfirmDecision = onConfirmDecision,
        )
    }
}

@Composable
private fun ConsoleHeaderBar(
    setupReady: Boolean,
    setupExpanded: Boolean,
    dynamicPillEnabled: Boolean,
    onToggleSetup: () -> Unit,
    onToggleDynamicPill: () -> Unit,
) {
    val p = SkyfallThemeTokens.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Skyfall",
            style = MaterialTheme.typography.headlineMedium,
            color = p.textPrimary,
            modifier = Modifier.weight(1f),
        )

        Row(
            modifier = Modifier
                .heightIn(min = 38.dp)
                .clip(RoundedCornerShape(19.dp))
                .background(p.surface)
                .border(1.dp, p.border, RoundedCornerShape(19.dp))
                .clickable(onClick = onToggleSetup)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (setupReady) p.success else p.warning),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (setupReady) "Ready" else "Setup",
                style = MaterialTheme.typography.labelMedium,
                color = p.textPrimary,
            )
            Spacer(modifier = Modifier.width(2.dp))
            Icon(
                imageVector = if (setupExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = if (setupExpanded) "Hide setup" else "Show setup",
                tint = p.textSecondary,
                modifier = Modifier.size(16.dp),
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(if (dynamicPillEnabled) p.surfaceRaised else p.surface)
                .border(
                    1.dp,
                    if (dynamicPillEnabled) p.borderStrong else p.border,
                    CircleShape,
                )
                .clickable(onClick = onToggleDynamicPill),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Layers,
                contentDescription = if (dynamicPillEnabled) "Disable Dynamic Island" else "Enable Dynamic Island",
                tint = if (dynamicPillEnabled) p.accent else p.textMuted,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun SetupBanner(
    setupReady: Boolean,
    accessibilityEnabled: Boolean,
    micGranted: Boolean,
    hasBrain: Boolean,
    onOpenRestrictedSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onOpenProvidersTab: () -> Unit,
    onEnableDemoMode: () -> Unit,
) {
    val p = SkyfallThemeTokens.palette
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = p.surface,
        border = BorderStroke(1.dp, p.border),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = if (setupReady) "Device checks passed" else "Finish setup to control your phone",
                style = MaterialTheme.typography.titleSmall,
                color = p.textPrimary,
            )
            SetupInlineItem(
                label = "1. Restricted Settings & Accessibility",
                done = accessibilityEnabled,
                primaryText = if (accessibilityEnabled) "On" else "Enable",
                onPrimary = onOpenAccessibilitySettings,
                secondaryText = if (!accessibilityEnabled) "App Info" else null,
                onSecondary = onOpenRestrictedSettings,
            )
            SetupInlineItem(
                label = "2. Microphone Access",
                done = micGranted,
                primaryText = if (micGranted) "Granted" else "Allow",
                onPrimary = onRequestMicPermission,
            )
            SetupInlineItem(
                label = "3. AI Provider or Demo",
                done = hasBrain,
                primaryText = "Providers",
                onPrimary = onOpenProvidersTab,
                secondaryText = if (!hasBrain) "Use Demo" else null,
                onSecondary = onEnableDemoMode,
            )
        }
    }
}

@Composable
private fun SetupInlineItem(
    label: String,
    done: Boolean,
    primaryText: String,
    onPrimary: () -> Unit,
    secondaryText: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    val p = SkyfallThemeTokens.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 42.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(if (done) p.success else p.warning),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = p.textPrimary,
            modifier = Modifier.weight(1f),
        )
        if (secondaryText != null && onSecondary != null) {
            Text(
                text = secondaryText,
                style = MaterialTheme.typography.labelSmall,
                color = p.textSecondary,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onSecondary)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
        }
        Text(
            text = primaryText,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = if (done) p.textMuted else p.accent,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onPrimary)
                .padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConsoleEmptyState(
    providerLabel: String,
    modelLabel: String,
    shortcuts: List<String>,
    onOpenProvidersTab: () -> Unit,
    onRunShortcut: (String) -> Unit,
) {
    val p = SkyfallThemeTokens.palette
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.Start,
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 38.dp)
                .clip(RoundedCornerShape(19.dp))
                .background(p.surface)
                .border(1.dp, p.border, RoundedCornerShape(19.dp))
                .clickable(onClick = onOpenProvidersTab)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = providerLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = p.textPrimary,
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = modelLabel,
                style = MaterialTheme.typography.labelSmall,
                color = p.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = "Talk, or type a command.",
            style = MaterialTheme.typography.headlineMedium,
            color = p.textPrimary,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Works from inside the app or anywhere via the top Dynamic Island pill.",
            style = MaterialTheme.typography.bodySmall,
            color = p.textSecondary,
        )

        if (shortcuts.isNotEmpty()) {
            Spacer(modifier = Modifier.height(18.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                shortcuts.take(6).forEach { shortcut ->
                    Box(
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.surface)
                            .border(1.dp, p.border, RoundedCornerShape(12.dp))
                            .clickable { onRunShortcut(shortcut) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = shortcut,
                            style = MaterialTheme.typography.labelMedium,
                            color = p.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CommandDock(
    uiState: AgentUiState,
    settings: SkyfallSettings,
    commandText: String,
    onCommandTextChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onToggleGuideMode: (Boolean) -> Unit,
    onStartVoice: () -> Unit,
    onCancelVoice: () -> Unit,
    onStopAll: () -> Unit,
    onConfirmDecision: (Boolean) -> Unit,
) {
    val p = SkyfallThemeTokens.palette
    val isListening = uiState.phase == AgentPhase.LISTENING
    val isLive = uiState.isLiveSession || uiState.phase == AgentPhase.LIVE
    val isBusy = uiState.phase in setOf(
        AgentPhase.THINKING,
        AgentPhase.ACTING,
        AgentPhase.GUIDING,
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(p.canvas)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (uiState.phase != AgentPhase.IDLE) {
            ActivePhaseBanner(
                uiState = uiState,
                onCancelVoice = onCancelVoice,
                onStopAll = onStopAll,
                onConfirmDecision = onConfirmDecision,
            )
        }

        // Compact 3-segment mode row
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModeChip(
                label = "Act",
                selected = !settings.guideMode && !isLive,
                onClick = {
                    if (isLive) ServiceBridge.onStopLiveModeRequest?.invoke()
                    onToggleGuideMode(false)
                },
            )
            ModeChip(
                label = "Guide",
                selected = settings.guideMode && !isLive,
                onClick = {
                    if (isLive) ServiceBridge.onStopLiveModeRequest?.invoke()
                    onToggleGuideMode(true)
                },
            )
            ModeChip(
                label = if (isLive) "Live ${formatDuration(uiState.liveSecondsElapsed)}" else "Live",
                selected = isLive,
                liveDot = isLive,
                onClick = { ServiceBridge.onToggleLiveModeRequest?.invoke() },
            )
        }

        // Pill input + primary 48dp Mic/Stop thumb CTA
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = p.surface,
            border = BorderStroke(1.dp, p.border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (commandText.isEmpty()) {
                        Text(
                            text = if (settings.guideMode) "Ask how to do something…" else "Ask Skyfall to do something…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = p.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = commandText,
                        onValueChange = onCommandTextChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = p.textPrimary),
                        cursorBrush = SolidColor(p.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { onSubmit() }),
                    )
                }

                if (commandText.isNotBlank()) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(p.surfaceRaised)
                            .clickable(onClick = onSubmit),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = "Send command",
                            tint = p.textPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.width(6.dp))

                if (isBusy || isLive || isListening) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(p.accent)
                            .clickable {
                                when {
                                    isListening -> onCancelVoice()
                                    isLive -> ServiceBridge.onStopLiveModeRequest?.invoke()
                                    else -> onStopAll()
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isListening) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Cancel voice",
                                tint = p.onAccent,
                                modifier = Modifier.size(20.dp),
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(14.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(p.onAccent),
                            )
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(p.accent)
                            .clickable(onClick = onStartVoice),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = "Speak command",
                            tint = p.onAccent,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeChip(
    label: String,
    selected: Boolean,
    liveDot: Boolean = false,
    onClick: () -> Unit,
) {
    val p = SkyfallThemeTokens.palette
    val bg = if (selected) p.accent else p.surface
    val fg = if (selected) p.onAccent else p.textSecondary
    val border = if (selected) p.accent else p.border

    Row(
        modifier = Modifier
            .heightIn(min = 38.dp)
            .clip(RoundedCornerShape(19.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(19.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (liveDot) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(p.danger),
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
        )
    }
}

@Composable
private fun ActivePhaseBanner(
    uiState: AgentUiState,
    onCancelVoice: () -> Unit,
    onStopAll: () -> Unit,
    onConfirmDecision: (Boolean) -> Unit,
) {
    val p = SkyfallThemeTokens.palette
    val borderColor = when (uiState.phase) {
        AgentPhase.CONFIRMING -> p.warning
        AgentPhase.ERROR -> p.danger
        else -> p.border
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = p.surface,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = when (uiState.phase) {
                        AgentPhase.LISTENING -> uiState.partialTranscript.ifBlank { "Listening…" }
                        AgentPhase.CONFIRMING -> uiState.confirmReason.ifBlank { "Confirm action" }
                        AgentPhase.LIVE -> "Live (${formatDuration(uiState.liveSecondsElapsed)}): ${uiState.partialTranscript.ifBlank { uiState.stepLabel }}"
                        else -> uiState.statusText
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = p.textPrimary,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (uiState.phase == AgentPhase.LISTENING) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.textSecondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onCancelVoice)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                } else if (uiState.phase == AgentPhase.LIVE) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "End",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = p.danger,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { ServiceBridge.onStopLiveModeRequest?.invoke() }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                } else if (uiState.phase in setOf(AgentPhase.THINKING, AgentPhase.ACTING, AgentPhase.GUIDING)) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Stop",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = p.textPrimary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onStopAll)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            if (uiState.phase == AgentPhase.CONFIRMING) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    OutlinedButton(
                        onClick = { onConfirmDecision(false) },
                        border = BorderStroke(1.dp, p.border),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.heightIn(min = 42.dp),
                    ) {
                        Text("Cancel", color = p.textPrimary)
                    }
                    Button(
                        onClick = { onConfirmDecision(true) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = p.accent,
                            contentColor = p.onAccent,
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.heightIn(min = 42.dp),
                    ) {
                        Text("Allow", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun ActivityFeedRow(entry: ActionLogEntry) {
    val p = SkyfallThemeTokens.palette
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (entry.isError) p.danger else p.textSecondary),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = entry.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (entry.isError) p.danger else p.textPrimary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = formatTimestamp(entry.timestampMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = p.textMuted,
                    )
                }
                if (entry.detail.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = entry.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = p.textSecondary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        SkyfallDivider()
    }
}

private fun formatDuration(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    return String.format(Locale.US, "%d:%02d", safe / 60, safe % 60)
}

private fun formatTimestamp(ms: Long): String {
    val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    return fmt.format(Date(ms))
}

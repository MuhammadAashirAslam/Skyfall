package com.skyfall.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.skyfall.android.data.SkyfallSettings
import com.skyfall.android.ui.theme.SKYFALL_ACCENT_OPTIONS
import com.skyfall.android.ui.theme.SkyfallThemeTokens

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomizeScreen(
    settings: SkyfallSettings,
    accessibilityEnabled: Boolean,
    micGranted: Boolean,
    onSetThemeMode: (String) -> Unit,
    onSetAccentKey: (String) -> Unit,
    onSetCustomSystemPrompt: (String) -> Unit,
    onSetMaxTurns: (Int) -> Unit,
    onToggleVisionEnabled: (Boolean) -> Unit,
    onSetCustomShortcuts: (List<String>) -> Unit,
    onToggleDynamicPill: (Boolean) -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onToggleDirectGeminiAudio: (Boolean) -> Unit,
    onToggleSpeakReplies: (Boolean) -> Unit,
    onSelectVoice: (String) -> Unit,
    onToggleAutoConfirmSend: (Boolean) -> Unit,
    onLiveModelChange: (String) -> Unit,
    onLiveTimeoutChange: (Int) -> Unit,
    onOpenRestrictedSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestMicPermission: () -> Unit,
) {
    val p = SkyfallThemeTokens.palette
    var systemPromptDraft by remember(settings.customSystemPrompt) { mutableStateOf(settings.customSystemPrompt) }
    var newShortcutDraft by remember { mutableStateOf("") }
    var liveModelDraft by remember(settings.liveModel) { mutableStateOf(settings.liveModel) }

    LaunchedEffect(settings.customSystemPrompt) {
        if (systemPromptDraft != settings.customSystemPrompt) {
            systemPromptDraft = settings.customSystemPrompt
        }
    }
    LaunchedEffect(settings.liveModel) {
        if (liveModelDraft != settings.liveModel) {
            liveModelDraft = settings.liveModel
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(p.canvas)
            .statusBarsPadding(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item {
            Column {
                Text(
                    text = "Customize",
                    style = MaterialTheme.typography.headlineMedium,
                    color = p.textPrimary,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Theme, agent instructions, shortcuts, voice, and device permissions.",
                    style = MaterialTheme.typography.bodySmall,
                    color = p.textSecondary,
                )
            }
        }

        // 1) Appearance
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SkyfallSectionHeader(title = "Appearance")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        SkyfallSettings.THEME_SYSTEM to "System",
                        SkyfallSettings.THEME_DARK to "Dark",
                        SkyfallSettings.THEME_LIGHT to "Light",
                    ).forEach { (mode, label) ->
                        SkyfallChip(
                            label = label,
                            selected = settings.themeMode == mode,
                            onClick = { onSetThemeMode(mode) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Accent",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.textSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SKYFALL_ACCENT_OPTIONS.forEach { option ->
                        val swatchColor = if (option.key == SkyfallSettings.ACCENT_MONOCHROME) {
                            if (p.isDark) option.swatch else p.textPrimary
                        } else {
                            option.swatch
                        }
                        SkyfallChip(
                            label = option.label,
                            selected = settings.accentKey == option.key,
                            onClick = { onSetAccentKey(option.key) },
                            leadingDot = {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(swatchColor)
                                        .border(0.75.dp, p.borderStrong, CircleShape),
                                )
                            },
                        )
                    }
                }
            }
        }

        item { SkyfallDivider() }

        // 2) Agent Behavior
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SkyfallSectionHeader(
                    title = "Agent Behavior",
                    subtitle = "Appended to every Act, Guide, and Live turn.",
                )
                SkyfallTextField(
                    value = systemPromptDraft,
                    onValueChange = {
                        systemPromptDraft = it
                        onSetCustomSystemPrompt(it)
                    },
                    placeholder = "e.g. Prefer WhatsApp for chats, answer briefly, avoid heavy animations...",
                    singleLine = false,
                    minLines = 3,
                    maxLines = 6,
                )

                Text(
                    text = "Max Steps per Task",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.textSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(5, 10, 15, 25).forEach { count ->
                        SkyfallChip(
                            label = "$count steps",
                            selected = settings.maxTurns == count,
                            onClick = { onSetMaxTurns(count) },
                        )
                    }
                }

                SkyfallToggleRow(
                    title = "Attach Screen Screenshots (Vision)",
                    subtitle = "Send Set-of-Mark JPEG screenshots each turn; turn off for text-only local models",
                    checked = settings.visionEnabled,
                    onCheckedChange = onToggleVisionEnabled,
                )
            }
        }

        item { SkyfallDivider() }

        // 3) Quick Shortcuts
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Quick Shortcuts",
                        style = MaterialTheme.typography.titleSmall,
                        color = p.textPrimary,
                    )
                    Text(
                        text = "Reset",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.textSecondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSetCustomShortcuts(SkyfallSettings.DEFAULT_SHORTCUTS) }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }

                if (settings.customShortcuts.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        settings.customShortcuts.forEach { shortcut ->
                            Row(
                                modifier = Modifier
                                    .heightIn(min = 40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(p.surface)
                                    .border(1.dp, p.border, RoundedCornerShape(12.dp))
                                    .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = shortcut,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = p.textPrimary,
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            onSetCustomShortcuts(settings.customShortcuts.filterNot { it == shortcut })
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Remove $shortcut",
                                        tint = p.textSecondary,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        SkyfallTextField(
                            value = newShortcutDraft,
                            onValueChange = { newShortcutDraft = it },
                            placeholder = "Add a command shortcut…",
                        )
                    }
                    Button(
                        onClick = {
                            val clean = newShortcutDraft.trim()
                            if (clean.isNotEmpty()) {
                                onSetCustomShortcuts(settings.customShortcuts + clean)
                                newShortcutDraft = ""
                            }
                        },
                        enabled = newShortcutDraft.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = p.accent,
                            contentColor = p.onAccent,
                            disabledContainerColor = p.surfaceRaised,
                            disabledContentColor = p.textMuted,
                        ),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "Add shortcut",
                        )
                    }
                }
            }
        }

        item { SkyfallDivider() }

        // 4) Overlay, Voice & Safety
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SkyfallSectionHeader(title = "Overlay, Voice & Safety")

                SkyfallToggleRow(
                    title = "Dynamic Island Pill",
                    subtitle = "Floating top capsule and Quick-Type bar over any app",
                    checked = settings.dynamicPillEnabled,
                    onCheckedChange = onToggleDynamicPill,
                )
                SkyfallToggleRow(
                    title = "\"Hey Skyfall\" Wake Word",
                    subtitle = "Screen-on only · Silent on-device · Pauses for media and calls",
                    checked = settings.wakeWordEnabled,
                    onCheckedChange = onToggleWakeWord,
                )
                SkyfallToggleRow(
                    title = "Direct Gemini Audio",
                    subtitle = "Send raw mic audio straight to Gemini when Gemini provider is active",
                    checked = settings.directGeminiAudio,
                    onCheckedChange = onToggleDirectGeminiAudio,
                )
                SkyfallToggleRow(
                    title = "Speak Replies",
                    subtitle = "Read short action summaries aloud",
                    checked = settings.speakReplies,
                    onCheckedChange = onToggleSpeakReplies,
                )

                Text(
                    text = "Voice (Gemini TTS & Live)",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.textSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SkyfallSettings.PRESET_VOICES.forEach { voice ->
                        SkyfallChip(
                            label = voice,
                            selected = settings.voiceName == voice,
                            onClick = { onSelectVoice(voice) },
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                SkyfallToggleRow(
                    title = "Auto-confirm Send",
                    subtitle = "Skip confirmation prompt when you explicitly say \"and send\"",
                    checked = settings.autoConfirmSend,
                    onCheckedChange = onToggleAutoConfirmSend,
                )

                Text(
                    text = "Gemini Live Model & Idle Auto-Stop",
                    style = MaterialTheme.typography.labelMedium,
                    color = p.textSecondary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SkyfallSettings.PRESET_LIVE_MODELS.forEach { preset ->
                        SkyfallChip(
                            label = preset,
                            selected = settings.liveModel == preset,
                            onClick = {
                                liveModelDraft = preset
                                onLiveModelChange(preset)
                            },
                        )
                    }
                }
                SkyfallTextField(
                    value = liveModelDraft,
                    onValueChange = {
                        liveModelDraft = it
                        if (it.isNotBlank()) onLiveModelChange(it.trim())
                    },
                    placeholder = "Custom Live model ID",
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(30, 45, 90).forEach { sec ->
                        SkyfallChip(
                            label = "${sec}s idle",
                            selected = settings.liveIdleTimeoutSec == sec,
                            onClick = { onLiveTimeoutChange(sec) },
                        )
                    }
                }
            }
        }

        item { SkyfallDivider() }

        // 5) Permissions & Open Source Info
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SkyfallSectionHeader(title = "Permissions")
                PermissionActionRow(
                    icon = Icons.Rounded.Security,
                    title = "Allow Restricted Settings",
                    subtitle = "App Info → ⋮ → Allow restricted settings (sideloaded APKs)",
                    done = accessibilityEnabled,
                    actionLabel = "App Info",
                    onAction = onOpenRestrictedSettings,
                )
                PermissionActionRow(
                    icon = Icons.Rounded.AccessibilityNew,
                    title = "Accessibility Service",
                    subtitle = if (accessibilityEnabled) "Connected" else "Required for reading screen & tapping",
                    done = accessibilityEnabled,
                    actionLabel = if (accessibilityEnabled) "Open" else "Enable",
                    onAction = onOpenAccessibilitySettings,
                )
                PermissionActionRow(
                    icon = Icons.Rounded.Mic,
                    title = "Microphone",
                    subtitle = if (micGranted) "Granted" else "Required for voice & wake word",
                    done = micGranted,
                    actionLabel = if (micGranted) "Granted" else "Allow",
                    onAction = onRequestMicPermission,
                )

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Skyfall v0.2.0 · MIT Open Source · Zero telemetry · Bring your own API",
                    style = MaterialTheme.typography.labelSmall,
                    color = p.textMuted,
                )
            }
        }
    }
}

@Composable
private fun PermissionActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    done: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    val p = SkyfallThemeTokens.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(p.surface)
            .border(1.dp, p.border, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (done) Icons.Rounded.Check else icon,
            contentDescription = null,
            tint = if (done) p.success else p.textSecondary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = p.textPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = p.textSecondary,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        OutlinedButton(
            onClick = onAction,
            border = BorderStroke(1.dp, p.border),
            shape = RoundedCornerShape(10.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            modifier = Modifier.heightIn(min = 40.dp),
        ) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelSmall,
                color = p.textPrimary,
            )
        }
    }
}

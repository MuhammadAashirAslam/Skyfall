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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skyfall.android.brain.AgentCoordinator
import com.skyfall.android.brain.FetchModelsResult
import com.skyfall.android.brain.ProviderCatalog
import com.skyfall.android.brain.ProviderModelFetcher
import com.skyfall.android.brain.ProviderPreset
import com.skyfall.android.data.SkyfallSettings
import com.skyfall.android.ui.theme.SkyfallThemeTokens
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProvidersScreen(
    settings: SkyfallSettings,
    onApplyPreset: (ProviderPreset) -> Unit,
    onSaveApiKey: (String) -> Unit,
    onSaveBaseUrl: (String) -> Unit,
    onSelectModel: (String) -> Unit,
    onSetBudgetUsd: (Double) -> Unit,
    onResetBudget: () -> Unit,
) {
    val p = SkyfallThemeTokens.palette
    val scope = rememberCoroutineScope()
    val httpClient = remember { AgentCoordinator.defaultHttpClient() }

    val activePreset = remember(settings.presetId, settings.provider, settings.baseUrl) {
        ProviderCatalog.findPreset(settings.presetId, settings.provider, settings.baseUrl)
    }

    var apiKeyDraft by remember(settings.apiKey) { mutableStateOf(settings.apiKey) }
    var baseUrlDraft by remember(settings.baseUrl) { mutableStateOf(settings.baseUrl) }
    var modelDraft by remember(settings.model) { mutableStateOf(settings.model) }
    var showKey by remember { mutableStateOf(false) }

    var isFetchingModels by remember { mutableStateOf(false) }
    var fetchResult by remember { mutableStateOf<FetchModelsResult?>(null) }
    var modelFilter by remember { mutableStateOf("") }

    LaunchedEffect(settings.apiKey) {
        if (apiKeyDraft != settings.apiKey) apiKeyDraft = settings.apiKey
    }
    LaunchedEffect(settings.baseUrl) {
        if (baseUrlDraft != settings.baseUrl) baseUrlDraft = settings.baseUrl
    }
    LaunchedEffect(settings.model) {
        if (modelDraft != settings.model) modelDraft = settings.model
    }
    LaunchedEffect(activePreset.id) {
        fetchResult = null
        modelFilter = ""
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
                    text = "Providers",
                    style = MaterialTheme.typography.headlineMedium,
                    color = p.textPrimary,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Open-source BYOK hub. Use any API key, local Ollama endpoint, or offline demo.",
                    style = MaterialTheme.typography.bodySmall,
                    color = p.textSecondary,
                )
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SkyfallSectionHeader(
                    title = "Select Provider",
                    subtitle = "Tap any provider to pre-fill endpoint & recommended models.",
                )
                val rows = ProviderCatalog.PRESETS.chunked(2)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    rows.forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            pair.forEach { preset ->
                                ProviderDirectoryTile(
                                    preset = preset,
                                    selected = preset.id == activePreset.id,
                                    onClick = { onApplyPreset(preset) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        if (settings.provider != SkyfallSettings.PROVIDER_DEMO) {
            item {
                SkyfallDivider()
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SkyfallSectionHeader(
                        title = "${activePreset.name} Connection",
                        subtitle = if (activePreset.requiresKey) {
                            "Encrypted on-device with Android Keystore (AES-256-GCM)."
                        } else {
                            "API key is optional for local or open endpoints."
                        },
                    )

                    Text(
                        text = "API Key",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.textSecondary,
                    )
                    SkyfallTextField(
                        value = apiKeyDraft,
                        onValueChange = {
                            apiKeyDraft = it
                            onSaveApiKey(it)
                        },
                        placeholder = activePreset.keyHint.ifBlank { "Optional token" },
                        visualTransformation = if (showKey) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { showKey = !showKey }) {
                                Icon(
                                    imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (showKey) "Hide key" else "Show key",
                                    tint = p.textSecondary,
                                )
                            }
                        },
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = p.textMuted,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "Never leaves your phone except to call the endpoint below.",
                            style = MaterialTheme.typography.labelSmall,
                            color = p.textMuted,
                        )
                    }

                    if (settings.provider == SkyfallSettings.PROVIDER_OPENAI_COMPAT) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Base URL",
                            style = MaterialTheme.typography.labelMedium,
                            color = p.textSecondary,
                        )
                        SkyfallTextField(
                            value = baseUrlDraft,
                            onValueChange = {
                                baseUrlDraft = it
                                onSaveBaseUrl(it)
                            },
                            placeholder = activePreset.baseUrl.ifBlank { "https://api.example.com/v1" },
                        )
                    }

                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Model ID",
                        style = MaterialTheme.typography.labelMedium,
                        color = p.textSecondary,
                    )
                    SkyfallTextField(
                        value = modelDraft,
                        onValueChange = {
                            modelDraft = it
                            if (it.isNotBlank()) onSelectModel(it.trim())
                        },
                        placeholder = activePreset.defaultModel.ifBlank { "Enter any model ID" },
                    )

                    if (activePreset.suggestedModels.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            activePreset.suggestedModels.forEach { presetModel ->
                                SkyfallChip(
                                    label = presetModel,
                                    selected = settings.model == presetModel,
                                    onClick = {
                                        modelDraft = presetModel
                                        onSelectModel(presetModel)
                                    },
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = {
                                if (!isFetchingModels) {
                                    isFetchingModels = true
                                    scope.launch {
                                        fetchResult = ProviderModelFetcher.fetchModels(
                                            httpClient = httpClient,
                                            providerType = settings.provider,
                                            baseUrl = baseUrlDraft,
                                            apiKey = apiKeyDraft,
                                        )
                                        isFetchingModels = false
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = p.accent,
                                contentColor = p.onAccent,
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            if (isFetchingModels) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = p.onAccent,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (isFetchingModels) "Testing…" else "Test & Fetch Models",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    fetchResult?.let { res ->
                        Text(
                            text = res.message,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = if (res.ok) p.success else p.danger,
                        )
                        if (res.ok && res.models.isNotEmpty()) {
                            if (res.models.size > 10) {
                                SkyfallTextField(
                                    value = modelFilter,
                                    onValueChange = { modelFilter = it },
                                    placeholder = "Filter ${res.models.size} live models…",
                                )
                            }
                            val filtered = res.models.filter {
                                modelFilter.isBlank() || it.contains(modelFilter.trim(), ignoreCase = true)
                            }.take(36)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                filtered.forEach { liveModel ->
                                    SkyfallChip(
                                        label = liveModel,
                                        selected = settings.model == liveModel,
                                        onClick = {
                                            modelDraft = liveModel
                                            onSelectModel(liveModel)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            SkyfallDivider()
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Budget & Usage",
                            style = MaterialTheme.typography.titleSmall,
                            color = p.textPrimary,
                        )
                        val capText = if (settings.budgetUsd <= 0.0) {
                            "No limit"
                        } else {
                            String.format(Locale.US, "$%.2f", settings.budgetUsd)
                        }
                        Text(
                            text = String.format(
                                Locale.US,
                                "Est. $%.4f / %s  (%d in · %d out)",
                                settings.estimatedSpentUsd,
                                capText,
                                settings.totalInputTokens,
                                settings.totalOutputTokens,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = p.textSecondary,
                        )
                    }
                    OutlinedButton(
                        onClick = onResetBudget,
                        border = BorderStroke(1.dp, p.border),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.heightIn(min = 42.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            tint = p.textPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Reset", color = p.textPrimary, style = MaterialTheme.typography.labelMedium)
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(5.0 to "$5", 15.0 to "$15", 50.0 to "$50", 0.0 to "No limit").forEach { (amt, label) ->
                        SkyfallChip(
                            label = label,
                            selected = kotlin.math.abs(settings.budgetUsd - amt) < 0.001,
                            onClick = { onSetBudgetUsd(amt) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderDirectoryTile(
    preset: ProviderPreset,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = SkyfallThemeTokens.palette
    Surface(
        modifier = modifier
            .heightIn(min = 72.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) p.surfaceRaised else p.surface,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) p.accent else p.border,
        ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = preset.name,
                    style = MaterialTheme.typography.titleSmall,
                    color = p.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (selected) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(p.accent),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "Selected",
                            tint = p.onAccent,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = preset.subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = p.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

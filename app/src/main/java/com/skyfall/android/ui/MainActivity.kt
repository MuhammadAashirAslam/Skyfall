package com.skyfall.android.ui

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.skyfall.android.SkyfallApp
import com.skyfall.android.accessibility.SkyfallAccessibilityService
import com.skyfall.android.core.ServiceBridge
import com.skyfall.android.data.SkyfallSettings
import com.skyfall.android.ui.theme.SkyfallTheme
import com.skyfall.android.ui.theme.SkyfallThemeTokens
import kotlinx.coroutines.launch

private data class NavDestination(
    val label: String,
    val icon: ImageVector,
)

private val NAV_DESTINATIONS = listOf(
    NavDestination("Console", Icons.Rounded.Terminal),
    NavDestination("Providers", Icons.Rounded.Hub),
    NavDestination("Customize", Icons.Rounded.Tune),
)

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        val app = application as SkyfallApp
        val settingsStore = app.settingsStore
        val coordinator = app.coordinator
        val voiceController = app.voiceController
        val wakeWordEngine = app.wakeWordEngine

        setContent {
            val scope = rememberCoroutineScope()
            val uiState by coordinator.uiState.collectAsState()
            val settings by settingsStore.settingsFlow.collectAsState(initial = SkyfallSettings())
            val bridgeConnected by ServiceBridge.accessibilityConnected.collectAsState()

            val systemDark = isSystemInDarkTheme()
            val resolvedDark = when (settings.themeMode) {
                SkyfallSettings.THEME_DARK -> true
                SkyfallSettings.THEME_LIGHT -> false
                else -> systemDark
            }

            LaunchedEffect(resolvedDark) {
                val barStyle = if (resolvedDark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
            }

            SkyfallTheme(
                themeMode = settings.themeMode,
                accentKey = settings.accentKey,
            ) {
                var selectedTab by rememberSaveable { mutableIntStateOf(0) }
                var micGranted by remember { mutableStateOf(hasMicPermission()) }
                var systemAccessibilityOn by remember { mutableStateOf(isAccessibilityEnabled(this)) }

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions(),
                ) { results ->
                    micGranted = results[Manifest.permission.RECORD_AUDIO] ?: hasMicPermission()
                    if (micGranted) {
                        wakeWordEngine.refresh()
                    }
                }

                // Request runtime permissions gently on first entry if not yet granted.
                LaunchedEffect(Unit) {
                    val missing = buildList {
                        if (!hasMicPermission()) add(Manifest.permission.RECORD_AUDIO)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            !hasNotificationPermission()
                        ) {
                            add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                    if (missing.isNotEmpty()) {
                        permissionLauncher.launch(missing.toTypedArray())
                    }
                }

                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            micGranted = hasMicPermission()
                            systemAccessibilityOn = isAccessibilityEnabled(this@MainActivity)
                            wakeWordEngine.refresh()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                val accessibilityEnabled = bridgeConnected || systemAccessibilityOn
                val p = SkyfallThemeTokens.palette

                Scaffold(
                    containerColor = p.canvas,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    bottomBar = {
                        SkyfallBottomNavBar(
                            selectedIndex = selectedTab,
                            onSelectTab = { selectedTab = it },
                        )
                    },
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .consumeWindowInsets(innerPadding)
                            .imePadding(),
                    ) {
                        when (selectedTab) {
                            0 -> HomeScreen(
                                uiState = uiState,
                                settings = settings,
                                accessibilityEnabled = accessibilityEnabled,
                                micGranted = micGranted,
                                onOpenRestrictedSettings = { openAppDetailsSettings() },
                                onOpenAccessibilitySettings = { openAccessibilitySettings() },
                                onRequestMicPermission = {
                                    permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                                },
                                onEnableDemoMode = {
                                    scope.launch {
                                        settingsStore.applyProviderPreset(
                                            presetId = "demo",
                                            provider = SkyfallSettings.PROVIDER_DEMO,
                                            baseUrl = "",
                                            defaultModel = "demo",
                                        )
                                    }
                                },
                                onOpenProvidersTab = { selectedTab = 1 },
                                onToggleGuideMode = { enabled ->
                                    scope.launch { settingsStore.setGuideMode(enabled) }
                                },
                                onToggleDynamicPill = { enabled ->
                                    scope.launch { settingsStore.setDynamicPillEnabled(enabled) }
                                },
                                onSubmitCommand = { text ->
                                    coordinator.submitCommand(text)
                                },
                                onClearLogs = {
                                    coordinator.clearLogs()
                                },
                                onStartVoice = {
                                    if (hasMicPermission()) {
                                        voiceController.startListening()
                                    } else {
                                        permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                                    }
                                },
                                onCancelVoice = {
                                    voiceController.cancelListening()
                                },
                                onStopAll = {
                                    voiceController.cancelListening()
                                    coordinator.stopAll()
                                },
                                onConfirmDecision = { allow ->
                                    coordinator.confirmDecision(allow)
                                },
                            )

                            1 -> ProvidersScreen(
                                settings = settings,
                                onApplyPreset = { preset ->
                                    scope.launch {
                                        settingsStore.applyProviderPreset(
                                            presetId = preset.id,
                                            provider = preset.providerType,
                                            baseUrl = preset.baseUrl,
                                            defaultModel = preset.defaultModel,
                                        )
                                    }
                                },
                                onSaveApiKey = { key ->
                                    scope.launch { settingsStore.setApiKey(key) }
                                },
                                onSaveBaseUrl = { url ->
                                    scope.launch { settingsStore.setBaseUrl(url) }
                                },
                                onSelectModel = { model ->
                                    scope.launch { settingsStore.setModel(model) }
                                },
                                onSetBudgetUsd = { budget ->
                                    scope.launch { settingsStore.setBudgetUsd(budget) }
                                },
                                onResetBudget = {
                                    scope.launch { settingsStore.resetUsage() }
                                },
                            )

                            else -> CustomizeScreen(
                                settings = settings,
                                accessibilityEnabled = accessibilityEnabled,
                                micGranted = micGranted,
                                onSetThemeMode = { mode ->
                                    scope.launch { settingsStore.setThemeMode(mode) }
                                },
                                onSetAccentKey = { key ->
                                    scope.launch { settingsStore.setAccentKey(key) }
                                },
                                onSetCustomSystemPrompt = { text ->
                                    scope.launch { settingsStore.setCustomSystemPrompt(text) }
                                },
                                onSetMaxTurns = { count ->
                                    scope.launch { settingsStore.setMaxTurns(count) }
                                },
                                onToggleVisionEnabled = { enabled ->
                                    scope.launch { settingsStore.setVisionEnabled(enabled) }
                                },
                                onSetCustomShortcuts = { list ->
                                    scope.launch { settingsStore.setCustomShortcuts(list) }
                                },
                                onToggleDynamicPill = { enabled ->
                                    scope.launch { settingsStore.setDynamicPillEnabled(enabled) }
                                },
                                onToggleWakeWord = { enabled ->
                                    if (enabled && !hasMicPermission()) {
                                        permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                                    }
                                    scope.launch { settingsStore.setWakeWordEnabled(enabled) }
                                },
                                onToggleDirectGeminiAudio = { enabled ->
                                    scope.launch { settingsStore.setDirectGeminiAudio(enabled) }
                                },
                                onToggleSpeakReplies = { enabled ->
                                    scope.launch { settingsStore.setSpeakReplies(enabled) }
                                },
                                onSelectVoice = { voice ->
                                    scope.launch { settingsStore.setVoiceName(voice) }
                                },
                                onToggleAutoConfirmSend = { enabled ->
                                    scope.launch { settingsStore.setAutoConfirmSend(enabled) }
                                },
                                onLiveModelChange = { model ->
                                    scope.launch { settingsStore.setLiveModel(model) }
                                },
                                onLiveTimeoutChange = { seconds ->
                                    scope.launch { settingsStore.setLiveIdleTimeoutSec(seconds) }
                                },
                                onOpenRestrictedSettings = { openAppDetailsSettings() },
                                onOpenAccessibilitySettings = { openAccessibilitySettings() },
                                onRequestMicPermission = {
                                    permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun hasNotificationPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    private fun openAppDetailsSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    private fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    private fun isAccessibilityEnabled(context: Context): Boolean {
        val target = ComponentName(context, SkyfallAccessibilityService::class.java)
        val flattened = target.flattenToString()
        val shortFlattened = target.flattenToShortString()

        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val activeList = runCatching {
            am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        }.getOrNull().orEmpty()
        if (activeList.any { it.id == flattened || it.id == shortFlattened }) {
            return true
        }

        val enabledSetting = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )
        }.getOrNull().orEmpty()
        return enabledSetting.split(':').any {
            it.equals(flattened, ignoreCase = true) || it.equals(shortFlattened, ignoreCase = true)
        }
    }
}

@Composable
private fun SkyfallBottomNavBar(
    selectedIndex: Int,
    onSelectTab: (Int) -> Unit,
) {
    val p = SkyfallThemeTokens.palette
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(p.surface)
            .navigationBarsPadding(),
    ) {
        SkyfallDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NAV_DESTINATIONS.forEachIndexed { idx, dest ->
                val selected = idx == selectedIndex
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (selected) p.surfaceRaised else p.surface)
                        .clickable { onSelectTab(idx) }
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = dest.icon,
                        contentDescription = dest.label,
                        tint = if (selected) p.accent else p.textMuted,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = dest.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) p.textPrimary else p.textMuted,
                    )
                }
            }
        }
    }
}

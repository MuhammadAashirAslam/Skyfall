# Contributing to Skyfall

Pull requests, bug reports, and device compatibility notes are welcome!

## Prerequisites
- **JDK 17+**
- **Android SDK** (`platforms/android-37.0` or `android-36`, `build-tools/36.0.0`, `platform-tools`)

Create `local.properties` in the repository root pointing to your Android SDK:
```properties
sdk.dir=C\:\\Users\\<YOU>\\AppData\\Local\\Android\\Sdk
```

## Build & Test
```powershell
# Run all JVM unit & E2E integration tests + build debug & release APKs
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
```

## Architecture Overview
- `core/` — Shared contracts (`DeviceControlBackend`, `AgentUiState`, `ServiceBridge`)
- `screen/` — Pure-JVM `UiNode`, `TreeCompressor`, and Set-of-Mark `MarkLayout`
- `accessibility/` — `SkyfallAccessibilityService`, `AccessibilityExecutor`, `IdleWaiter`, `MarkPainter`, `AppLauncher`, `SkyfallTileService`
- `brain/` — `InstantRouter` (Tier 0), `CommandGrammar`, `SafetyGate`, `GeminiStreamClient` (Tier 1), `GeminiLiveClient` + `LiveSessionController` (Tier 2), `AgentCoordinator`
- `overlay/` — `DynamicIslandOverlay` & `OverlayLifecycleOwner`
- `voice/` — Main-thread `SpeechRecognizer` + `TextToSpeech`
- `ui/` — Jetpack Compose `HomeScreen`, `SettingsSheet`, `MainActivity`
- `data/` — `SecretVault` (Android Keystore) & `SettingsStore`

## PR Guidelines
- Keep pure-JVM logic (`InstantRouter`, `CommandGrammar`, `SafetyGate`, `TreeCompressor`, `MarkLayout`, `GeminiLiveProtocol`) free of `android.*` dependencies so unit tests remain fast on the JVM.
- Add or update unit tests in `app/src/test/` for any router, grammar, safety, or protocol change.
- Never commit API keys or signing keystores.

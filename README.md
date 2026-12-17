<h1 align="center">Skyfall for Android</h1>

<p align="center">
  <b>Talk, it taps.</b> An open-source, voice-first Android agent with a floating <b>Dynamic Island</b> companion over any app.<br>
  No root · No PC · No ADB · Built for Gemini Flash &amp; any OpenAI-compatible model
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?logo=android&logoColor=white" alt="Android 11+">
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin & Compose">
  <img src="https://img.shields.io/badge/Gemini%20Live-Real--Time%20Voice%20%2B%20Vision-4285F4?logo=googlegemini&logoColor=white" alt="Gemini Live">
  <img src="https://img.shields.io/badge/License-MIT-blue" alt="License: MIT">
</p>

---

## Why Skyfall?

OpenAI's **Skydive** and desktop tools like **Freefall** brought real-time *"talk and it acts"* control to macOS and Windows. **Skyfall** brings that same speed-first architecture to **Android**:

- **Speculative Mid-Sentence Launching & Monochrome Dynamic Island UI:** Launches unambiguous apps/sites the instant you name them mid-sentence while keeping the monochrome `#0A0A0B` Dynamic Island listening until you finish. Includes a Quick-Type inline drawer, animated Canvas waveform, Skydive `■` Stop button, and Android **Quick Settings Tile**.
- **Direct Gemini Native Audio Input (Bypasses Android STT):** When configured with your Gemini API key, Act Mode records adaptive VAD 16 kHz WAV audio and sends your raw voice straight alongside the Set-of-Mark screenshot — dramatically sharper accuracy on accents, names, emails, and mixed speech than stock Android `SpeechRecognizer`.
- **Natural Gemini Native TTS + Neural Fallback:** Speaks short, conversational replies using Gemini Native TTS (`Zephyr`, `Puck`, `Kore`, `Aoede`, `Fenrir`) with automatic high-quality Google Neural `TextToSpeech` fallback offline.
- **Tier 0 Instant Local Router (< 50 ms, $0 API cost):** Everyday actions never wait on a cloud round trip:
  - *"Open YouTube and search Markiplier"* → opens directly to YouTube search results
  - *"Go to google.com and search AI news"* → opens Chrome straight to the results
  - *"Open WhatsApp and search Sarah"* → launches WhatsApp & uses the live Accessibility search bar
  - *"Open Gmail, write an email to alex@example.com that are you coming to the meeting tonight, and click send"* → pre-fills Gmail's Compose screen instantly via `mailto:`, then hands off to the AI + Safety Gate to confirm **Send**
- **Tier 1 Line-by-Line Streaming Brain + Set-of-Mark Vision:** For multi-step tasks, Skyfall compresses the Accessibility tree and paints **Set-of-Mark** numbered corner badges `[1]`, `[2]`, `[3]` onto downscaled 540px JPEG screenshots for **Gemini Flash** over raw SSE, executing **each command line the moment its newline streams in** with event-driven `IdleWaiter` settle detection.
- **Tier 2 Real-Time Gemini Live Mode (Full-Duplex Voice + Vision):** Tap **LIVE** for an always-on WebSocket (`BidiGenerateContent`) session streaming 16 kHz echo-cancelled PCM audio + change-gated Set-of-Mark screen frames (<= 1 FPS) with `NON_BLOCKING` tool execution, `200 ms` VAD, instant barge-in interruption, automatic model fallback, configurable idle auto-stop (`30s`/`45s`/`90s`), and selectable prebuilt voices (`Zephyr`/`Puck`/`Kore`/`Aoede`/`Fenrir`).
- **Click-Through Tap Rings & Guide Mode:** Full-screen non-touchable overlay highlights the exact button before tapping. Switch on **Guide Mode** to point and explain *without* clicking anything.
- **Safety Gate, Keystore Vault & Hardware Kill Switch:**
  - API keys are encrypted at rest with **Android Keystore (AES-256-GCM)**.
  - Always confirms before **Send, Pay, Buy, Delete, Uninstall, Transfer, or Submit** (with a floating **Cancel / Allow** card in the Dynamic Island).
  - Never reads or types into password fields (`hand_to_user` pause).
  - **Double-press Volume Down** within 600 ms halts everything immediately.
- **Open-Source 10-Provider BYOK Hub & Customization:** Built-in presets for **OpenRouter**, **Wally (RunAnywhere)**, **Google Gemini**, **OpenAI**, **Groq**, **Fireworks AI**, **Together AI**, **Ollama / Local**, any **Custom OpenAI-Compat** endpoint, plus **Offline Demo Mode** — complete with live **`Test & Fetch Models`**, Light/Dark/System themes, 5 accent colors, editable custom system instructions, configurable max steps, vision toggle, and editable quick shortcuts.

---

## Comparison

| Feature | OpenAI Skydive | Freefall | OpenPhoneUse | **Skyfall** |
|---|---|---|---|---|
| **Platform** | macOS | macOS (Win/Linux preview) | Android 11+ | **Android 11+** |
| **Open Source** | No | Yes (MIT) | Yes (MIT) | **Yes (MIT)** |
| **Standalone on Phone** | No | No | Yes | **Yes** |
| **Dynamic Island Top Pill** | Desktop companion | Menu bar + companion | Bottom dock | **Top Dynamic Island + FX Ring** |
| **Sub-50ms Local Router** | No | Yes (desktop) | No | **Yes (Deep links, apps, email, taps)** |
| **Line-by-Line Streaming** | Yes | Yes | No | **Yes (SSE)** |
| **Models** | OpenAI only ($100+/mo) | Any BYOK / Local | Any BYOK | **Gemini, OpenRouter, Wally, Groq, Fireworks, Ollama, Demo** |

---

## Quick Setup on Android (11+)

1. **Install the APK** (`app-debug.apk` or release APK).
2. **Allow Restricted Settings (Android 13–16 sideload step):**
   - Open **Settings → Apps → Skyfall → ⋮ (top right) → Allow restricted settings** (the in-app Setup Checklist takes you there in one tap).
3. **Enable Accessibility:** **Settings → Accessibility → Skyfall → On**.
4. **Grant Microphone** and pick a provider in the **Providers** tab (or tap **Use Demo** to try it with zero API keys).

*(Note for Samsung Galaxy devices: If sideloading is blocked, temporarily disable **Settings → Security & privacy → Auto Blocker** during install.)*

---

## Build from Source

Requirements: JDK 17+ and Android SDK (`platforms/android-37.0` / `build-tools/36.0.0`).

```bash
git clone https://github.com/MuhammadAashirAslam/Skyfall.git
cd Skyfall

# macOS / Linux
./gradlew :app:testDebugUnitTest :app:assembleDebug

# Windows PowerShell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

Output APK:
```text
app/build/outputs/apk/debug/app-debug.apk
```

---

## Architecture

- `screen/` — `UiNode`, `ScreenSnapshot`, `TreeCompressor`, and `MarkLayout` (Set-of-Mark tag placement)
- `accessibility/` — `SkyfallAccessibilityService`, `SkyfallTileService`, `AccessibilityExecutor` (`takeScreenshot()`, `MarkPainter`, `dispatchGesture()`, `ACTION_SET_TEXT`, deep links), `IdleWaiter`, `AppLauncher`
- `brain/` — `InstantRouter` + `EarlyActionMatcher` (Tier 0 + mid-sentence launching), `CommandGrammar`, `SafetyGate`, `ProviderCatalog` + `ProviderModelFetcher` (BYOK directory & `/models` discovery), `GeminiStreamClient` (Tier 1 SSE + inline WAV audio + OpenAI-Compat + Demo), `GeminiTtsClient` (24 kHz Native TTS), `GeminiLiveClient` + `LiveSessionController` (Tier 2 real-time `NON_BLOCKING` audio/video WebSocket), `AgentCoordinator`, `AgentPrompt`
- `overlay/` — Monochrome `DynamicIslandOverlay` (`TYPE_ACCESSIBILITY_OVERLAY` top pill with Quick-Type drawer, LIVE pill, and crisp target highlight ring) & `OverlayLifecycleOwner`
- `voice/` — `NativeAudioRecorder` + `WavEncoder` (Direct Gemini audio VAD), `VoiceController` (Gemini 24 kHz TTS + Google Neural TTS fallback + `SpeechRecognizer`), `WakeWordEngine` (silent on-device `"Hey Skyfall"` pre-roll detector)
- `ui/` — Customizable 3-tab Light/Dark Jetpack Compose (`HomeScreen` Console, `ProvidersScreen`, `CustomizeScreen`, `SkyfallComponents`, `MainActivity`)
- `data/` — `SecretVault` (Android Keystore AES-256-GCM) & `SettingsStore` (DataStore Preferences + token/cost meter)

## License

MIT — see [LICENSE](LICENSE).

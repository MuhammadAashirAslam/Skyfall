# Security & Privacy Policy

Skyfall controls your Android device locally on-device using Android's `AccessibilityService` and sends screen/voice context only to the AI provider you explicitly configure.

## Data Boundaries
- **What stays local:** API keys are stored encrypted at rest using **Android Keystore (`AES/GCM/NoPadding`, 256-bit key)** inside DataStore (`SecretVault.kt`). There is no Skyfall telemetry server or backend.
- **Passwords & Secure Screens:**
  - `TreeCompressor` never reads or forwards text from nodes marked `isPassword == true` (they are masked as `[password]`).
  - `SafetyGate` intercepts any attempt to type into or tap a password node (`HandToUser`).
  - Banking and `FLAG_SECURE` screens cause `takeScreenshot()` to return `captureBlocked = true` with no image attached.
- **Irreversible Action Confirmation:** Taps or actions matching `send`, `pay`, `buy`, `purchase`, `checkout`, `order`, `transfer`, `delete`, `remove`, `uninstall`, `erase`, `reset`, `post`, `publish`, `submit`, or `confirm` pause in a floating **Cancel / Allow** confirmation card in the Dynamic Island.
- **Hardware Kill Switch:** Double-pressing **Volume Down** within 600 ms immediately halts active automation, cancels pending confirmations, and ends any Live session.
- **No Sensitive Store-Blocked Permissions:** Skyfall intentionally omits `READ_SMS`, `SEND_SMS`, `CALL_PHONE`, `READ_CALL_LOG`, and `READ_CONTACTS`.

## Reporting a Vulnerability
If you discover a security or privacy issue, please open a private GitHub Security Advisory on the repository rather than posting exploit details in a public issue.

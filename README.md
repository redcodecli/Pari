# Pari — Real-Time Anime Voice Assistant for Android

Pari is a native Android hands-free voice companion built with **Kotlin 2.3**, **Jetpack Compose (Material 3)**, **Hilt**, **Room**, **CameraX**, **OkHttp**, **kotlinx.serialization**, and the **Gemini Live API (`BidiGenerateContent`)**.

- **Audio contract**: raw 16-bit LE PCM, **16 kHz mono** input · **24 kHz mono** output (no WAV/MP3 wrapping)
- **Model constant**: [`PariConstants.DEFAULT_LIVE_MODEL`](app/src/main/java/com/pari/assistant/core/config/PariConstants.kt) = `gemini-live-1` (change one line to switch to `gemini-3.8-live` or `gemini-4-live`)
- **Persona file**: [`PariPersona.kt`](app/src/main/java/com/pari/assistant/core/gemini/PariPersona.kt)
- **Lip-sync & avatar**: 4 pixel-aligned layered PNG anime characters (`sakura`, `midnight`, `neon`, `classic`) × 14 layers in `app/src/main/res/drawable-nodpi/` (regenerate with `python3 scripts/generate_avatar_sprites.py`)

---

## 1. Get a Gemini API Key

1. Open [Google AI Studio](https://aistudio.google.com/apikey) and sign in with your Google account.
2. Click **Create API key** and copy it.
3. Open **Pari → Settings → Gemini API Key**, tap **Paste**, and tap **Test key**.
   - The key is encrypted at rest via **Android Keystore (AES-256-GCM)** inside `noBackupFilesDir/gemini_key.enc`.
   - It is **never logged**, **never hardcoded**, and sent **only** to `generativelanguage.googleapis.com` (via the `x-goog-api-key` header, with query-param fallback only if a handshake returns 401/403).

---

## 2. Build & Install

Requirements: **Android Studio (2025.2+ / AGP 9.0.1)** or **JDK 17+ & Android SDK 36 (Android 16)** with Gradle 9.1.

```bash
# Generate or regenerate the layered avatar PNG sprites (already committed)
python3 scripts/generate_avatar_sprites.py

# Debug build & install on a connected Android 8.0–16 device (minSdk 26, targetSdk 36)
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk

# Release minified APK (R8 full mode enabled)
./gradlew assembleRelease
```

---

## 3. Enable Special Phone-Control Permissions

Pari works without root and never requests a permission until you enable or use the feature.

1. **Microphone** — tap the Mic button (or enable in Settings → Permissions Dashboard).
2. **Accessibility Service** (needed for `tap`, `type_text`, `scroll`, `read_screen`, `press_back/home/recents`, WhatsApp auto-send, and YouTube first-result tap):
   - Open **Settings → Permissions Dashboard → Accessibility → Enable**.
   - Choose **Pari Phone Control** and toggle it **On**.
   - On Android 13+ sideloaded APKs: if greyed out, open **App info → ⋮ → Allow restricted settings**, then return to Accessibility.
3. **Notification Access** (needed to read & reply to WhatsApp notifications via `RemoteInput`):
   - Open **Settings → Permissions Dashboard → Notification access → Enable**.
   - Toggle **Pari Message Access** **On**.
   - OTPs, verification codes, UPI/bank debit/credit alerts, and password notifications are **hard-filtered out**.
4. **Modify System Settings / DND / Overlay / Battery Optimisation**: each row in Settings deep-links straight to its exact Android system page.
5. **Screen Capture (`MediaProjection`)**: Android requires manual runtime consent per session; use **Scan → Screen** to share a frame or save a screenshot.

### Honest Non-Root Android Limitations
- **Wi-Fi / Bluetooth toggling**: blocked for third-party apps since Android 10 → Pari opens the official system panel (`Settings.Panel.ACTION_WIFI` / Bluetooth settings).
- **OTPs, banking SMS, silent payments**: strictly blocked by design and filtered out inside `PariNotificationListenerService`, `PariAccessibilityService.readScreenText()`, and `SystemControlTools.clipboardRead()`.
- **Confirmation safety gate**: `send_whatsapp`, `send_sms`, `make_call`, and `take_screenshot` show an explicit **Haan / Nahi** chip above the dock unless you disable *"Confirm before sending messages/calls"* in Settings.

---

## 4. Estimated Cost per Minute (Gemini Live API)

Gemini Live bills by tokens (~25 audio tokens/sec):

| Direction | Token Rate | Equivalent per Active Minute |
|---|---|---|
| Audio Input (user speech) | ~$3.00 / 1M tokens | **~$0.005 / min** |
| Audio Output (Pari speech) | ~$12.00 / 1M tokens | **~$0.018 / min** |

Because conversational context grows across turns, typical real-world two-way voice calls average **~$0.03 to $0.07 per total minute**. Pari silently refreshes the WebSocket session at **15 minutes** to keep context bounded and prevent overflow. (Check current Google AI Studio pricing for your billing tier.)

---

## 5. Google Play Data Safety & Privacy Notes

- **No developer server**: Pari has zero backend servers, zero ads, and zero analytics SDKs.
- **Audio & prompts**: streamed directly from the device to `generativelanguage.googleapis.com` using the user's own API key.
- **Local storage only**: API key (Keystore AES-256-GCM encrypted), settings (`DataStore`), and optional `remember()`/`recall()` memories (`Room`). `android:allowBackup="false"` and backup/transfer exclusion rules prevent local secrets from leaving the device.
- **Installed app discovery (`QUERY_ALL_PACKAGES`)**: used strictly to match spoken app names against `ACTION_MAIN` / `CATEGORY_LAUNCHER` apps.

---

## 6. Architecture Overview

```text
app/src/main/java/com/pari/assistant/
 ├─ core/
 │   ├─ audio/        AudioRecordSource (16 kHz), AudioTrackSink (24 kHz), VolumeMeter, VoicePreviewPlayer
 │   ├─ config/       PariConstants (DEFAULT_LIVE_MODEL, sample rates, hygiene timers)
 │   ├─ di/           AppModule (Hilt, OkHttp, Json, Room)
 │   ├─ gemini/       LiveProtocol, LiveSessionClient, LiveSessionState, PariPersona, ApiKeyValidator
 │   ├─ memory/       PariDatabase, MemoryDao, MemoryEntity (Room)
 │   ├─ network/      NetworkMonitor (ConnectivityManager StateFlow)
 │   ├─ permissions/  PermissionHelper (statuses, runtime arrays, deep links)
 │   ├─ security/     ApiKeyStore (Android Keystore AES-256-GCM)
 │   └─ settings/     SettingsRepository (DataStore), AvatarCharacter, GeminiVoices (30 voices)
 ├─ feature/
 │   ├─ home/         HomeScreen, HomeViewModel, AvatarView, LipSyncEngine, MicDock
 │   ├─ chat/         ChatSheet, TranscriptStore
 │   ├─ scan/         ScanSheet (CameraX Photo / MediaProjection Screen / Live 1 fps)
 │   ├─ settings/     SettingsScreen, SettingsViewModel
 │   └─ onboarding/   OnboardingScreen (3 pages)
 ├─ phonecontrol/     AppLauncher, AlarmTimerTool, SystemControlTools, YouTubeAndMediaTool,
 │                    CommAndCalendarTools, ContextAndMemoryTools, AccessibilityAndScreenTools,
 │                    PhoneToolDeclarations (36 declarations), ToolRouter
 ├─ service/          PariForegroundService, PariAccessibilityService,
 │                    PariNotificationListenerService, ScreenCaptureService, OverlayBubbleService
 ├─ ui/theme/         PariTheme (dark design tokens)
 ├─ PariApplication.kt
 └─ MainActivity.kt
```

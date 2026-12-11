# Svaira (`org.svaira.browser`)

> **Your Web. Your Rules.** — A fast, privacy-first Android browser with built-in ad & tracker blocking, Picture-in-Picture (PiP), Background Media Playback, Reader Mode + Read Aloud, and Bring-Your-Own-Key (BYOK) Cloud AI Copilot.

## Features
- **Ad & Tracker Blocker:** Host-suffix (`assets/filters/ad_hosts.txt`) + URL path/query pattern filtering, popup/redirect blocking, cosmetic DOM cleanup, and per-site live blocked logs.
- **Picture-in-Picture (PiP) & Background Playback:** Auto-PiP on leaving active video tabs plus a foreground `BackgroundMediaService` with notification media controls and page-visibility protection.
- **BYOK Cloud AI Copilot:** Supports Google Gemini, OpenAI, Anthropic, OpenRouter, and custom OpenAI-compatible endpoints with keys encrypted at rest via Android KeyStore (`AES/GCM/NoPadding`).
- **Multi-Tab & Incognito Isolation:** Private tabs disable persistent storage/caching and clear session cookies on close.
- **Reader Mode & Read Aloud:** Clean article extraction with theme/font customization and Android TextToSpeech playback.
- **In-App Diagnostic Logs:** Bounded ring-buffer logger + file export with secret redaction and UI filter/copy/clear panel.

## Local Build & Tests

> **Prerequisites:** Android SDK platform `android.jar` (API 30+), `build-tools` (`aapt`, `d8`, `zipalign`, `apksigner`), JDK, and Node.js. Copy or symlink `android.jar` into the repository root before building.

```bash
node --test tests/browser_core.test.js
bash -n build_apk.sh
bash build_apk.sh
```

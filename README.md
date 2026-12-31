# Flowra (OmniFlow Browser)

High-performance 120FPS multi-session Chromium browser for Android (Kotlin + Jetpack Compose) engineered to run 5 concurrent Google AI Studio tabs and isolated PWAs with zero background throttling, persistent logins, offline Room bookmarks/history, Brave-style downloads, and an autonomous AI Studio agent.

## Run Locally

**Prerequisites:** Android Studio (with JDK 21 & Android SDK 36)

1. Open Android Studio.
2. Select **Open** and choose this project directory.
3. Ensure `.env` exists in the project root (a default template with `GEMINI_API_KEY=""` is included). Set `GEMINI_API_KEY` if needed.
4. Build and run the `debug` variant directly on an emulator or physical device (uses Android's default debug signing config automatically if `debug.keystore` is not present).

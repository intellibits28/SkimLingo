# Privacy

SkimLingo supports two translation modes and includes no SkimLingo server, user account, analytics, telemetry, or advertising service:

- **Local Mode (offline default):** Translates single-line text and books (`.epub`, `.md`, `.txt`) on the device using your imported VoxNexus MT `.gguf` model with zero network traffic.
- **Optional Cloud Mode (BYOK - Bring Your Own Key):** Inactive until you explicitly configure a provider (`GEMINI`, `OPENAI`, `OPENROUTER`, or `CUSTOM`), save your own API key, and grant Cloud consent for that exact `(provider, model, endpoint, key)` target. When dispatched, text is sent directly over HTTPS to your chosen provider under that provider's own terms and privacy policy. You can revoke Cloud consent or delete your saved API key anytime in Cloud settings.

## What is stored locally on the device

- **Single-text translations (Home screen):** Held only in active UI state during your session and not written to persistent app storage.
- **Book translation & user artifacts:** Book jobs, source/translated segments, `translation_cache`, per-pair glossaries, user-imported `.md`/`.txt` Cloud skills (`noBackupFilesDir/cloud/user_skills/`), Cloud provider profiles, persisted `Last ping` latency metadata, and Cloud request/usage records are stored in app-private storage so resume, review, and export work reliably across restarts.
- **API keys & GGUF model files:** API keys are stored encrypted using Android Keystore / `EncryptedSharedPreferences` (`SecretKeyStore`), kept out of Compose UI state and error logs, and read only inside the IO/network execution path. Imported `.gguf` models are verified with SHA-256 checksums and kept in `noBackupFilesDir/models/` (`Delete imported model?` removes them from About without modifying the original file you picked).
- **No cloud backup:** `android:allowBackup="false"` excludes app-private data from Android Auto Backup; uninstalling the app deletes all app-private databases, keys, skills, preferences, and imported model copies.
- **Exported files:** When you export a translated `.epub`, `.md`, `.txt`, or glossary JSON, SkimLingo writes only to the Storage Access Framework (SAF) destination you select.

## Permissions and clipboard

- **`INTERNET`:** Requested solely for optional Cloud Mode requests you initiate (`Test connection`, `Models` fetch, consent-gated translation). Local Mode never initiates network calls.
- **`FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_DATA_SYNC` / `POST_NOTIFICATIONS`:** Used only to keep active book translation jobs alive with `Pause` / `Resume` / `Stop` notification controls.
- **No microphone (`RECORD_AUDIO`):** SkimLingo never requests microphone access.
- **Clipboard:** Reads the clipboard only when you tap Paste, writes only when you tap Copy, and never stores raw API keys on the clipboard.
- **External links:** Tapping model, license, or provider links opens them in your external browser, which is governed by its own privacy practices.

## Development builds

Debug builds can read a model placed in the app's external files directory and accept test cases through an explicit debug activity command. These development hooks are not available in release builds. Test-case output is written to the Android system log by the debug hook; do not use private text in those fixtures.

For security issues, see [SECURITY.md](SECURITY.md).

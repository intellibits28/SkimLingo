# SkimLingo

> Language: **English** | [Burmese / Myanmar (README.my.md)](README.my.md)

**SkimLingo** (`ai.skimlingo.app`) is an Android (`minSdk 28`, `arm64-v8a`) text and book translation app supporting **offline Local Mode** via GGUF models and **optional Bring-Your-Own-Key (BYOK) Cloud Mode**. The fresh-install default language pair is **English -> Myanmar (`en -> my`)**.

- Current prerelease: [`v0.2.0-beta.3`](https://github.com/intellibits28/SkimLingo/releases/tag/v0.2.0-beta.3) (published `2026-12-29`)
- Myanmar User Guide: [docs/USER_GUIDE.my.md](docs/USER_GUIDE.my.md)
- Developer & Status Docs: [docs/STATUS.md](docs/STATUS.md) | [docs/DECISIONS.md](docs/DECISIONS.md) | [docs/DEFERRED.md](docs/DEFERRED.md) | [docs/HANDOFF.md](docs/HANDOFF.md)

---

## 1. Local Mode vs. Cloud Mode (BYOK)

| Feature | Local Mode (Default) | Cloud Mode (Optional BYOK) |
| --- | --- | --- |
| **Execution** | Runs entirely on-device via `voxnexus-mt.cpp` and imported `.gguf` weights | Calls your configured `GEMINI`, `OPENAI`, `OPENROUTER`, or `CUSTOM` (`https`) endpoint directly via `HttpURLConnection` |
| **Network Traffic** | Zero network traffic | Uses `INTERNET` permission **only** after saving provider settings + API key and granting explicit consent |
| **Key & Secret Storage** | None required | Hardware-backed `SecretKeyStore` (`EncryptedSharedPreferences` / Android Keystore, `android:allowBackup="false"`), masked UI, blank-on-edit |
| **Single-Text Translation** | Streaming output + `Stop` + timings | Direct provider call, sanitized against leaked `<thought>...</thought>` / `</thought>` prefixes, manual retry on `OUTCOME_UNKNOWN` |
| **Books & Files (`.epub`, `.md`, `.txt`)** | Script-aware chunking, thermal auto-pause, Room resume, glossary, QA & validated atomic export | All Local book features plus optional bundled & user-imported custom skills (`P-05a`) and per-segment Cloud `Re-translate` |
| **Fallback Behavior** | On-device only | Strict target pinning (`FallbackGuard`): never silently falls back to another provider or Local Mode |

> **Cloud Quota Tip:** Free-tier provider API keys can hit rate or quota limits during large or overnight whole-book runs, surfacing as intermittent `HTTP 429` (`RESPONSE_LOST`) or `OUTCOME_UNKNOWN` pauses (`cloud-outcome-unknown`). Translating chapter-by-chapter is recommended; see [docs/USER_GUIDE.my.md](docs/USER_GUIDE.my.md) for `Retry` vs `Discard` guidance.

---

## 2. Model Download & Import (Local Mode)

SkimLingo keeps the APK compact (`~9.1 MB`) by not bundling model weights inside the installer.

1. Download a compatible GGUF translation model on your phone or computer:
   - Default model repository: [`voxnexusai/VoxNexus-MT-0.6B-GGUF`](https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF) (for example `VoxNexus-MT-0.6B-Q4_0.gguf`)
2. Open SkimLingo on the **Local** tab and tap **Import model** (or **About -> Import another model**), then select the `.gguf` file.
3. SkimLingo checks available free space (`64 MB` margin), validates the GGUF header, copies it into app-private `noBackupFilesDir`, and stores/verifies its SHA-256 digest (`ModelIntegrityVerifier`).
4. To reclaim storage later without touching Cloud keys or book jobs, open **About -> Delete imported model**.

---

## 3. Install & Upgrade Warning

- **Requirements:** Android 9 (`API 28`) or later on `arm64-v8a` hardware.
- **Debug -> Release Signing Mismatch (`allowBackup="false"`):**
  - GitHub Actions test builds (`skimlingo-m1-debug-apk`) use a debug certificate, whereas [`v0.2.0-beta.3`](https://github.com/intellibits28/SkimLingo/releases/tag/v0.2.0-beta.3) and future releases use the release Scheme v3 certificate.
  - Android **cannot upgrade in place** between different signing keys. Switching from a CI debug build to a signed release build requires **uninstalling the debug APK first**.
  - Because `android:allowBackup="false"` is enforced for Keystore/privacy safety, **uninstalling deletes all app-private data**: Room book jobs, `translation_cache`, glossaries, imported GGUF models, custom skills, Cloud profiles, and stored API keys. Export finished books and Glossary JSON files before uninstalling.

---

## 4. Verifying `v0.2.0-beta.3` Release Downloads

Always verify both file integrity (`SHA256SUMS.txt`) and the APK Signature Scheme v3 certificate before installing.

### 1) Check SHA-256 Checksums
Download `SkimLingo-v0.2.0-beta.3-arm64-v8a-release.apk` and `SHA256SUMS.txt` into the same directory and run:
```bash
sha256sum -c SHA256SUMS.txt --ignore-missing
```
Expected `v0.2.0-beta.3` SHA-256 digests:
- `SkimLingo-v0.2.0-beta.3-arm64-v8a-release.apk`: `1552896c1b1d9a45bf5c754633fb369b37f0400f152e79d1173bc49318087838`
- `SkimLingo-v0.2.0-beta.3.cdx.json` (CycloneDX SBOM): `c2b74e8040f07fbdaa162228c109bfee963aa4403336d6ca2b3b8bf252e98920`
- `SkimLingo-v0.2.0-beta.3-symbols.zip` (R8 `mapping.txt`): `3871d6ab2defac400228ca4160b57c5116ca848892beccd59fb418d728484acd`

### 2) Verify APK Signing Certificate
```bash
apksigner verify --print-certs --verbose SkimLingo-v0.2.0-beta.3-arm64-v8a-release.apk
```
Confirm `Verified using v3 scheme (APK Signature Scheme v3): true` and signer certificate SHA-256 digest (case-insensitive):
```text
4D:53:7F:5E:8B:F0:4F:7C:11:09:5A:1A:CA:67:29:65:43:8F:5C:68:65:D5:52:A3:7E:0A:E8:0F:77:68:9B:D7
```

---

## 5. Privacy Summary

- **No SkimLingo server, account, analytics, ads, or microphone (`RECORD_AUDIO`) permission.**
- **Local Mode:** 100% on-device with zero network access once your `.gguf` file is imported.
- **Cloud Mode (BYOK):** Network calls occur only to the provider/endpoint you explicitly save and consent to; your API key remains in Android Keystore on your device.
- **Private Storage:** Single-text translations are not saved. Book jobs, translation cache, glossaries, custom skills, Cloud profiles, hardware-backed API keys, and imported GGUF models remain in app-private storage (`android:allowBackup="false"`) and are erased on uninstall. See [PRIVACY.md](PRIVACY.md).

---

## 6. Licenses

- **SkimLingo App & `voxnexus-mt.cpp` Engine:** [MIT License](LICENSE) (`Copyright (c) 2026 VoxNexus`, downstream contributors).
- **Model Weights (`VoxNexus-MT-0.6B` / `Q4_0 GGUF`):** Not bundled in this repository; licensed separately under the **VoxNexus MT Community License 1.0** (`Copyright (c) 2026 CYBERNEXUS TECHNOLOGY PTE. LTD.`). Derived from **T5Gemma 2**, subject to the [Gemma Terms of Use](https://ai.google.dev/gemma/terms) and [Gemma Prohibited Use Policy](https://ai.google.dev/gemma/prohibited_use_policy).
- **Fonts & Third-Party Libraries:** `Noto Serif CJK` (`song_serif.otf`) and embedded `Noto Sans Myanmar` are licensed under **SIL Open Font License 1.1**; AndroidX, Jetpack Compose, Kotlin, and ggml third-party notices are listed in [NOTICE](NOTICE) and the release `.cdx.json` SBOM.

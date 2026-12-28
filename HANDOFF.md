# SkimLingo Engineering Handoff

- **Base `main` SHA:** `7aec3c23c5cbd12711f03a9afd55e8289b20c155` (PRs `#16` - `#25` merged)
- **Last Verified Device:** `Xiaomi Mi 11 Lite 5G NE`

---

## 1. Zero-Change Locks & Architectural Invariants

Do not modify the following surfaces without an explicit scope decision and separate review:

1. **Manifest, Backup & Permissions:**
   - `app/src/main/AndroidManifest.xml` (`android:allowBackup="false"`, `android.permission.RECORD_AUDIO` strictly forbidden, `.gguf` model files never packaged inside APKs).
2. **CI / Release Workflows & Supply Chain:**
   - `.github/workflows/ci.yml`
   - `.github/workflows/skimlingo-m1-apk.yml`
   - `tools/release/sbom.py`
   - All tracked Kotlin/code/doc files outside exempt paths (`values-*/strings.xml`, `tools/cloud/cases.tsv`, `gradlew`, `.png`/`.otf`/`.jar`) must remain pure 7-bit ASCII (enforced by `ci.yml`).
   - All UI string additions in `app/src/main/res/values/strings.xml` must pass `python tools/brand/make_brand.py --res app/src/main/res --check` against `song_serif.otf`.
3. **Cloud Transport & Frozen Prompt Identities:**
   - `app/src/main/java/ai/voxnexus/mt/demo/cloud/CloudTransport.kt` (`HttpURLConnection` transport).
   - `app/src/main/java/ai/voxnexus/mt/demo/cloud/PromptComposer.kt`, `CloudEngineIdentity.kt`, `CloudRequestIdentity.kt`.
   - `app/src/main/java/ai/voxnexus/mt/demo/cloud/BookCloudTranslationProvider.kt`, `CloudDispatchCoordinator.kt`.
   - `app/src/main/assets/cloud/baseline/baseline-my-v1.txt`.
   - Default Cloud book prompt SHA-256 hash (`97bd080ca91521ce1bdefeb68c409fe12f87656c5763c5d85a096271e1ad1fc0` when `skill = null`) must remain byte-identical, with zero glossary pre-replacement on source text.
   - Bundled Sagar skills (`app/src/main/assets/cloud/skills/*.txt`) stay pure-ASCII `\uXXXX`-escaped assets on the `P-05a` static allowlist (`CloudSkillCatalog.kt`); `sagar-style-mya-than-tint` stays gated (never default, `targetLanguage == "my"`, Book Cloud only, explicit opt-in confirmation dialog).
4. **Security Contract, Persistence & Non-Secret Ping Metadata:**
   - `app/src/main/java/ai/voxnexus/mt/demo/cloud/SecretKeyStore.kt`, `CloudProfileStore.kt`, `ConsentStore.kt`, `CloudPingStatusStore.kt`.
   - Raw API keys are strictly runtime/IO-only (`readForExecution(providerId)`) and never stored in Compose UI state, ViewModels, logs, or clipboard/selection paths; legacy key migration stays non-destructive and off the main thread.
   - `CloudPingStatusStore` stores only non-secret target-bound latency metadata (`endpointHash`, Base64 `modelId`, `credentialMarker`, `latencyMs`, `checkedAtEpochMs`) with zero auto-polling or ping-on-open.
   - `PersistenceModels.kt` (`TranslationCacheKeys`: `CHUNKING_VERSION = 3`, `PROCESSING_VERSION = 2`) and `EpubPersistenceCoordinator.kt` (`cloudPersistence` with `cacheEnabled = false`).
5. **Local GGUF Engine & Privacy Copy:**
   - `ModelStore.kt` (import/delete targets only `noBackupFilesDir/models/imported.{gguf,json}` and `.tmp` atomically), `EngineRepository.kt`, `Translator.kt`.
   - `privacy_summary` resource in `app/src/main/res/values/strings.xml`.

### Development Environment Notes (Termux / CI)
- Build toolchain requires JDK 17 (`/data/data/com.termux/files/usr/lib/jvm/java-17-openjdk`).
- Robolectric tests fail locally on Termux ARM64 (`UnsatisfiedLinkError` in native sqlite/graphics libs) and execute cleanly on GitHub Actions `x86_64`.
- `tools/brand/make_brand.py --check` requires `skia-pathops` on CI; verify `song_serif.otf` glyph coverage via `fontTools` locally when needed, and verify CI green before any merge.
- Always stage files explicitly with `git add -- <paths>` (never `git add -A` or `git add .`).

---

## 2. `Xiaomi Mi 11 Lite 5G NE` Hardware Gate Notes

Every release-train PR in `#16` - `#25` (code PRs `#16`, `#17`, `#18`, `#20`, `#22`, `#23`, `#25`) passed physical device verification on `Xiaomi Mi 11 Lite 5G NE`:

1. **Legacy Key Migration, Rename & Consent (PR `#16`):**
   - Existing legacy API key migration preserved stored keys non-destructively off the main thread.
   - Renaming a provider (`inimeG`) preserved `API Key saved (****xO6A)` and existing consent target binding.
   - Edit dialog initialized with a blank API key field; `Test connection` succeeded (`1062 ms`); changing the model (`gemma-4-26b-a4b-it`) triggered the required re-consent prompt before dispatch.
2. **GGUF Import, Explicit Model Delete & Live Fallback (PR `#17`):**
   - GGUF import transitioned cleanly (`Loading model...` -> `Ready`) and ran bidirectional Local translation (`hi` <-> English/Burmese).
   - `Delete imported model?` confirmation dialog removed the imported GGUF cleanly and transitioned UI state live to `No model` without force-closing, while Cloud fallback (`No local model available` -> `Use Cloud`) dispatched Cloud translation immediately.
3. **Home & Book Cloud Dispatch + Sagar Skill Guards (PR `#18`):**
   - `Books & files` defaulted to `Cloud skill: None (default)` in Cloud mode (`en -> my`).
   - `Cloud book skill` picker listed the 6 genre skills plus `Myanmar - Mya Than Tint style` (`~10.5K` token warning) when target was `my`, and hid `Myanmar - Mya Than Tint style` when target was not `my`.
   - `Export summary` dialog showed `Draft`, segment counts, and `Cancel` / `Export anyway`.
4. **3-Screenshot Polish Gate (PR `#20`):**
   - **Cloud Tab:** Displayed `Translate with Cloud.` / `Using your configured provider. Keys stay on this device.` / `Cloud` status indicator, and returned clean translation output (`Burmese greeting` -> `Hello`) with zero `</thought>` leakage.
   - **Cloud Settings:** Preserved configured API key, Cloud consent, connection latency (`1107 ms`), and token usage counters.
   - **Local Tab after Model Delete:** Restored the full `No model yet` + `Import model` guidance card with no stale output or token/timing stats chrome.
5. **Persisted `Ping` Latency Card Gate (PR `#22`, `48253.jpg` - `48257.jpg`):**
   - `Test connection` displayed `Last ping` on the connected provider card (`48253.jpg`, `48254.jpg`).
   - Navigating Back and reopening `Cloud settings` preserved `Last ping` without auto-pinging (`48254.jpg`).
   - `Display name`-only rename (`inimeG`) preserved `Last ping` (`48255.jpg`), changing `Model` cleared stale `Last ping` (`48256.jpg`), and a failed ping cleared stale latency cleanly (`48257.jpg`).
6. **Cloud Segment `Re-translate` Gate (PR `#23`, `48265.jpg` - `48271.jpg`):**
   - `Export summary` counts and formatting-loss section counts refreshed live after Cloud segment `Re-translate` (`48265.jpg` -> `48266.jpg`).
   - Inline `CloudPause` (`Retry (may charge again)` / `Discard paused request`) rendered inside `Review segments` and preserved prior `FLAGGED` / `FAILED` state without overwriting to `PENDING` (`48267.jpg`, `48268.jpg`).
   - Repeated segment `Re-translate` progressed `Needs review` and `Untranslated source words` counts cleanly while keeping `Re-translate` enabled without a local GGUF model (`48269.jpg` -> `48270.jpg` -> `48271.jpg`).
7. **`Review segments` Placeholder Badge Display Gate (PR `#25`, `48278.jpg`, `48279.jpg`, `48281.jpg`, `48282.jpg`):**
   - Read-only `SOURCE` and `TRANSLATION` previews in `Review segments` rendered `[bold 1]` / `[/bold 1]` / `[code N]` badges instead of raw sentinel tokens (`48278.jpg`, `48279.jpg`).
   - Tapping `Edit` kept raw `XBOLD1X` / `XCODE1X` tokens editable inside the text field alongside `epub_review_placeholder_edit_hint` (`48281.jpg`).
   - The review queue cleared cleanly after handling remaining segments (`48282.jpg`).

---

## 3. Recommended Next Narrow Follow-Ups

All Cloud UX polish PRs (`Ping` latency, segment `Re-translate`, and `Review segments` placeholder badge display) are now merged into `main`. Keep future backlog work small and single-purpose, starting each item with a read-only Scope Freeze:

1. **Backlog Option A -- `values-my` localization pass:**
   - Translate the English strings marked `tools:ignore="MissingTranslation"` in `app/src/main/res/values/strings.xml` into `app/src/main/res/values-my/strings.xml` and verify `make_brand.py --check`.
2. **Backlog Option B -- `P-05a` guarded user-imported custom skills:**
   - Design prompt-injection boundaries, size/token caps, schema validation, and explicit consent UX before relaxing the bundled `CloudSkillCatalog.kt` allowlist.

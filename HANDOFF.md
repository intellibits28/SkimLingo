# SkimLingo Engineering Handoff

- **Base `main` SHA:** `c23c9f9f38711d559fd9a510e6e326a9dba15d40` (PRs `#16` - `#20` merged)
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
   - `app/src/main/assets/cloud/baseline/baseline-my-v1.txt`.
   - Default Cloud book prompt SHA-256 hash (`97bd080ca91521ce1bdefeb68c409fe12f87656c5763c5d85a096271e1ad1fc0` when `skill = null`) must remain byte-identical, with zero glossary pre-replacement on source text.
   - Bundled Sagar skills (`app/src/main/assets/cloud/skills/*.txt`) stay pure-ASCII `\uXXXX`-escaped assets on the `P-05a` static allowlist (`CloudSkillCatalog.kt`); `sagar-style-mya-than-tint` stays gated (never default, `targetLanguage == "my"`, Book Cloud only, explicit opt-in confirmation dialog).
4. **Security Contract & Credential Stores:**
   - `app/src/main/java/ai/voxnexus/mt/demo/cloud/SecretKeyStore.kt`, `CloudProfileStore.kt`, `ConsentStore.kt`.
   - Raw API keys are strictly runtime/IO-only (`readForExecution(providerId)`) and never stored in Compose UI state, ViewModels, logs, or clipboard/selection paths; legacy key migration stays non-destructive and off the main thread.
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

Every release-train PR in `#16` - `#20` passed physical device verification on `Xiaomi Mi 11 Lite 5G NE`:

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
   - **Screenshot 1 (Cloud Tab):** Displayed `Translate with Cloud.` / `Using your configured provider. Keys stay on this device.` / `Cloud` status indicator, and returned clean translation output (`Burmese greeting` -> `Hello`) with zero `</thought>` leakage.
   - **Screenshot 2 (Cloud Settings):** Preserved configured API key, Cloud consent, connection latency (`1107 ms`), and token usage counters.
   - **Screenshot 3 (Local Tab after Model Delete):** Restored the full `No model yet` + `Import model` guidance card with no stale output or token/timing stats chrome.

---

## 3. Recommended Next Narrow PRs

Keep upcoming work in small, single-purpose PRs with clean rollback boundaries:

1. **Next PR A -- `Ping` latency & connection diagnostics polish:**
   - Improve latency/error/timeout presentation in Cloud settings and clear stale connection check status when endpoint or model fields change, without modifying `CloudTransport.kt` HTTP internals or `SecretKeyStore.kt`.
2. **Next PR B -- Per-segment `Re-translate` action:**
   - Allow re-translating an individual flagged, failed, or kept-original segment from the book review screen (preserving manually edited segments and keeping preflight/QA/formatting-loss counts strictly synchronized).

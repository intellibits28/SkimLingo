# SkimLingo Key Engineering & Product Decisions

Architectural and security decisions locked by the owner and verified in the codebase. Do not reverse any item below without an explicit Scope Freeze and lock unlock.

---

## 1. BYOK Cloud Security & Key Storage

- **No SkimLingo server or proxy:** Cloud translation communicates directly from device (`HttpURLConnection` in `CloudTransport.kt`) to user-configured HTTPS endpoints (`GEMINI`, `OPENAI`, `OPENROUTER`, `CUSTOM`).
- **Hardware-backed key isolation (`SecretKeyStore.kt`):** API keys are stored in `EncryptedSharedPreferences` / Android Keystore with `android:allowBackup="false"`, namespaced by immutable `profile.id`. Keys never enter Compose UI state, ViewModels, logs, or selection/clipboard export paths.
- **Masked card & blank-on-edit contract:** Configured cards display non-selectable `API Key saved (\\u2022\\u2022\\u2022\\u2022<last4>)` only when key length `>= 12`, otherwise 8 masked bullets (`\\u2022` x 8). Edit dialogs always start with `apiKeyDraft = ""` and `clearKeyRequested = false`; Cancel/dismiss causes zero storage mutation.
- **Non-destructive off-main-thread migration:** Legacy credential migration runs off the main thread without destructive deletion of legacy entries so failures never break existing local or cloud setups (`PR #16`).
- **Clipboard safety (PR `#36`):** The BYOK onboarding sheet never auto-reads the system clipboard; only an explicit `Clear clipboard` button clears sensitive paste contents.

---

## 2. Explicit Consent, Target Binding & Zero Silent Fallback

- **Consent bound to target tuple:** `ConsentStore` binds consent to `(providerId, modelId, endpointHash, credentialMarker)`. Editing model, endpoint, or API key invalidates prior consent and requires fresh `"I understand, allow Cloud"` confirmation; renaming display name preserves consent and `Last ping` latency (`PR #22`).
- **No silent fallback (`FallbackGuard.kt`):** Neither single-text nor book Cloud dispatch ever silently falls back to another provider or to Local GGUF mode (`fallbackProfile` is null by design). Mode separation between `Local` and `Cloud` is strict.

---

## 3. Manual Recovery for Ambiguous Network Requests (`OUTCOME_UNKNOWN`)

- **No automatic retry after submission ambiguity:** Once a Cloud request transitions through `SUBMITTING` and hits an uncertain network timeout/disconnect/partial response, state becomes `OUTCOME_UNKNOWN` (or `PARTIAL`).
- **Explicit billable consent before retry:** `Retry (may charge again)` vs `Discard paused request` / `Unknown outcomes` list puts retry authority strictly in the user's hands so SkimLingo never silently double-bills a user's API account.
- **Capacity pacing only where safe:** Pre-completion `429` / `503` handling follows bounded exponential backoff (`1s -> 2s -> 4s`, max `3` retries, `+/-20%` jitter, `10s` cap, or server `Retry-After` header via `RetryPolicy.kt`).

---

## 4. Inline Formatting Protection, Marker Repair & Display Badges

- **Deterministic sentinel tokens (`X<TYPE><N>X`):** `XEM1X`, `XBOLD1X`, `XCODE1X`, `XLINK1X`, `XMATH1X`, `XIMG1X`, `XNAME<N>X` protect inline markup, links, images, footnotes, code, math, and glossary terms across chunking and translation. Export fails closed on leaked sentinel tokens (`TranslationQaEvaluator` + atomic temp-file validation).
- **Bounded emphasis recovery (`PROCESSING_VERSION = 2`):** If emphasis restore fails or returns English copy-through on translatable text, SkimLingo retries once with emphasis stripped (keeping code/links/math/images/glossary protected) and flags formatting loss for the pre-export summary. Dropped image/note markers are re-appended at the block end rather than dropped.
- **Display-only badges (`ReviewPlaceholderDisplay.kt`, PR `#25`):** Read-only `SOURCE` and `TRANSLATION` cards inside `Review segments` render friendly badges like `[bold 1]` / `[code 1]`, while `Edit` operates on raw `X<TYPE><N>X` tokens with an explicit edit hint so persisted text, QA checks, and exports never change.

---

## 5. Prompt Assembly, No Glossary Pre-Replacement & Guarded Skills

- **No glossary pre-replacement:** Glossary terms are protected via deterministic `XNAME<N>X` placeholders and restored post-translation (`GlossaryMatcher` / `EpubGlossaryScreen`), rather than polluting prompts with pre-translated vocabulary lists.
- **Immutable book prompt hashes:** `PromptComposer.kt`, `CloudEngineIdentity.kt`, and `CloudRequestIdentity.kt` maintain fixed canonical prompt hashes so cache isolation (`I8`) stays deterministic across builds.
- **Guarded bundled & custom skills (`P-05a`, PRs `#18`, `#28`, `#29`):**
  - Bundled skills use a strict allowlist (`CloudSkillRouter`) and fail-closed asset validation. `sagar-style-mya-than-tint` carries a 4-layer gate: never default, `targetLanguage == "my"` only, Book Cloud mode only, and per-selection confirmation `AlertDialog` (`~10.5K` est. extra input tokens).
  - User-imported custom skills (`.md`/`.txt`, normalized to `custom-<slug>`, max `32 KB`, max `20` skills) enforce identical per-selection opt-in confirmation and auto-clear if deleted or incompatible with a newly chosen language pair.

---

## 6. Signed Release Packaging & Zero-Change Locks

- **Dedicated release signing (`PR #31`, `v0.2.0-beta.3`):** `.github/workflows/release.yml` requires `VNMT_KEYSTORE_*` secrets, builds R8-minified `arm64-v8a`-only APKs, enforces Scheme v3 signing while rejecting debug certificates, validates `INTERNET` allowlist (`make_release.py`), generates CycloneDX SBOM (`.cdx.json`), exports R8 `mapping.txt` (`-symbols.zip`), and writes `SHA256SUMS.txt` before manual prerelease creation after hardware smoke testing.
- **Upgrade warning (`allowBackup="false"`):** Debug-signed CI builds (`skimlingo-m1-debug-apk`) and release-signed builds (`SkimLingo-*-arm64-v8a-release.apk`) use different signing keys; switching requires uninstalling first, which deletes private Room DBs, imported models, custom skills, and hardware-backed keys.
- **Zero-change locks:** Do not modify `app/src/main/AndroidManifest.xml`, `.github/workflows/ci.yml`, `.github/workflows/skimlingo-m1-apk.yml`, `tools/release/sbom.py`, `CloudTransport.kt`, `SecretKeyStore.kt`, `privacy_summary` (unless explicitly approved), or the local GGUF pipeline without explicit owner sign-off.

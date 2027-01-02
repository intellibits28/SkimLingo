# Changelog

## Unreleased

Note: Tag `v0.2.0-beta.4` remains at `85bde6b6` (`2026-12-30`). No new release was made for `PR #43`, so the published `v0.2.0-beta.4` APK does not contain the `PR #43` fix.

- **Single-Text Cloud Task-Adherence & Placeholder Validation (PR `#43`):** Fixes the `2027-01-01` defect where `gemini-flash-lite-latest` answered the source question instead of translating it and rendered `"about me"` as `XEM1X`. Added `SINGLE_TEXT_TEMPLATE_VERSION = "prompt-template-single-text-v2"` in `PromptComposer.composeSingleText()` with Pigeonhole-bounded deterministic tag escalation (`selectSingleTextTag`), verbatim `<source_text>...</source_text>` wrapping, explicit data-only `[direction]` contract, and conditional boundary-aware placeholder guidance without unmatched `"XEM1X"` priming; added `SingleTextOutputValidator` (Option 2A narrow outer-wrapper unwrap + exact multiset `X[A-Z]+[1-9][0-9]*X` validation with zero normalization), billing-safe Room completion before fail-closed `cloud-placeholder-mismatch` rejection in `SingleTextCloudProvider`, and localized EN/`values-my` `cloud_error_placeholder_mismatch` in `TranslateViewModel.runCloud()` (Option C1). Book `PromptComposer.compose()` (`promptHash = 97bd080ca91521ce1bdefeb68c409fe12f87656c5763c5d85a096271e1ad1fc0`), `OpenAiCompatibleAdapter.kt` (no temperature change), `TranslationQaEvaluator.kt`, and Local VoxNexus remain untouched. Owner device smoke-test PASSED on `Xiaomi Mi 11 Lite 5G NE` with the original reproducer (faithful Burmese translation, zero `XEM1X` leakage, no pronoun inversion).
- **Bilingual README Release Alignment (PR `#42`):** Updated `README.md` and `README.my.md` download links, asset filenames, and SHA-256 verification instructions from `v0.2.0-beta.3` (`2026-12-29`) to published `v0.2.0-beta.4` (`2026-12-30`).

## 0.2.0-beta.4 - 2026-12-30

Fourth public SkimLingo beta prerelease (`ai.skimlingo.app`, signed `arm64-v8a` R8 release build; project resting after release).

- **Privacy, Onboarding & Docs Realignment (PR `#35`-`#37`):** Updated `About -> Privacy` (`PRIVACY.md` and `values-my`) to reflect Local offline + optional Cloud BYOK accurately; added BYOK API-key onboarding guide and `Clear clipboard` CTA; realigned canonical `docs/STATUS.md`, `docs/DEFERRED.md`, `docs/DECISIONS.md`, `docs/HANDOFF.md`, bilingual `README.md` / `README.my.md`, and Myanmar User Guide `docs/USER_GUIDE.my.md`.
- **Re-translate Loop, Combining-Mark Normalizer & Register-Mix Fixes (PR `#38`):** Drained all chunk request IDs in `BookCloudTranslationProvider.confirmPersisted()` and cleared stale `RESPONSE_RECEIVED` records for the job before explicit Cloud `retranslateSegment`; added UTN #11 `MyanmarUnicodeNormalizer` in `CloudOutputSanitizer`; tightened `TranslationQaEvaluator.detectBurmeseRegisterMix` to sentence-final endings (excluding the noun `U+1021 U+1019 U+100A U+103A`).
- **Cloud Quota UX & Read-Only Error Grouping (PR `#39`):** Documented likely free-tier quota/rate-limit throttling (`HTTP 429`, `OUTCOME_UNKNOWN` `Retry` vs `Discard`, chapter-by-chapter translation) in `docs/USER_GUIDE.my.md` and `README`; exposed read-only `failedCountsByError` grouping in `PreExportSummary`, `FailedSummaryCard`, and `PreExportSummaryDialog`.
- **Myanmar Contraction Guard & CJK / Orphan-Mark QA Flags (PR `#40`):** Guarded `U+103A U+102F` / `U+1030` contractions (`kywan-nup`) in `MyanmarUnicodeNormalizer`; flagged unexpected CJK ideograph leakage under `SOURCE_SCRIPT_BLEED` and literal `U+25CC` / orphan Myanmar dependent marks (`U+102B..U+103E`) under `NON_UNICODE_ZAWGYI` in `TranslationQaEvaluator`.
- **Deferred After `0.2.0-beta.4`:** Batch retry of failed segments with explicit `"may charge again"` consent (Part A Task 3 design-only) and in-app reader/TTS (SM Myanmar TTS evaluated as word-by-word and not adopted).

## 0.2.0-beta.3 - 2026-12-29

Third public SkimLingo beta prerelease (`ai.skimlingo.app`, first signed `arm64-v8a` R8 release build).

- **Optional Cloud Mode & Security Contract:** Added configurable Cloud providers (`GEMINI`, `OPENAI`, `OPENROUTER`, `CUSTOM`), hardware-backed `SecretKeyStore` with masked UI cards and non-destructive off-main-thread migration, explicit per-target Cloud consent, persisted `Last ping` latency card, and reasoning/`</thought>` output sanitization.
- **Model Management:** Added explicit `Delete imported model?` confirmation in About with live `EngineRepository` reload and no force-close.
- **Bundled & User-Imported Cloud Skills (`P-05a`):** Added guarded bundled Sagar Cloud book skills (with 4-layer gate on `sagar-style-mya-than-tint`), plus validated `.md`/`.txt` user-imported custom skills (`custom-<slug>`) with per-selection opt-in confirmation.
- **Review & Localization:** Added Cloud single-segment `Re-translate`, display-only placeholder badges inside `Review segments`, `values-my` Burmese UI localization, and `en -> my` fresh-install default language pair.
- **Signed Release Tooling:** Added `.github/workflows/release.yml`, migrated `tools/release/make_release.py` to `intellibits28/SkimLingo` (`ai.skimlingo.app`, `arm64-v8a` verification, `SHA256SUMS.txt`, R8 `mapping.txt` in `-symbols.zip`), and added `tools/release/test_make_release.py`.

## 0.2.0-beta.2 - 2026-12-20

Second public SkimLingo beta prerelease (`ai.skimlingo.app`, persistent debug signing key).

- **Markdown (`.md`) & Plain-Text (`.txt`) Intake/Export:** Unified `.epub` / `.md` / `.txt` picker, guarded encoding fallback, webpage hard-wrap repair, YAML front matter preservation, and paired Markdown emphasis/autolink/math/code placeholder protection.
- **Stage 1 Script-Aware Chunking & Retry (`CHUNKING_VERSION = 3`):** Replaced flat `640`-char budget with `180`-estimated-token budget, depth-0 placeholder-safe splitting, and unified depth-3 halving retry on `INPUT_TOO_LONG` / `OUTPUT_TRUNCATED`.
- **Stage 2 Formatting-Loss Tracking & Marker Repair (`PROCESSING_VERSION = 2`):** Added emphasis fallback retry on copy-through/restore failure, image/note marker re-append, and EPUB `<mark>`/`<img>` handling.
- **Stage 3 Import Notes, Preflight & Atomic Export:** Surfaced preserved-by-design blocks per chapter in Import Notes, unified Pre-export Preflight Summary counts, and validated temp-file atomic export replacement.

## 0.2.0-beta.1 - 2026-12-15

First public SkimLingo beta prerelease (`ai.skimlingo.app`).

- **Text & Reflowable EPUB Pipeline (M1-M4):** Offline single-text translation plus DRM-free reflowable EPUB intake/validation, package/TOC parsing, inline `X<TYPE><N>X` placeholder protection, deterministic `<book>_<lang>_bilingual.epub` and `<book>_<lang>.epub` exports, heading-driven OPF/TOC updates, and conditional SIL OFL `Noto Sans Myanmar` embedding when targeting Burmese (`my`).
- **Long-Run Reliability (M3):** Room persistence (`book_jobs`, `segment_states`, `translation_cache`, `glossary_entries`), cross-restart resume, `BookTranslationService` (`dataSync` foreground notification with `Pause` / `Resume` / `Stop`), `PowerManager` thermal cooldown auto-pause, battery/charger advisory, and rolling ETA.
- **Chunking, Glossary, QA & Integrity (M5-M6 + Follow-up):**
  - Raised plain-block chunk budget to `640` chars with bounded multi-level adaptive sub-chunk recovery (`80`-char floor).
  - Per-pair glossary with proper-noun candidate scanner, `XNAME<N>X` placeholder + post-replace protection, and SAF JSON import/export (`GlossaryJsonCodec`).
  - Stylistic single plain-text fallback retry (preserving strict `<a href>` checks), 9 QA flag reasons, flagged-included export semantics, and Review queue with per-flag bulk accept.
  - GGUF import & reload SHA-256 verification (`ModelIntegrityVerifier`) and portrait UI fixes (`HomeScreen` top bar and `EpubScreen` book action buttons).
- **CI & Beta Upgrades:** Persistent CI debug keystore signing and monotonic `GITHUB_RUN_NUMBER` `versionCode` for in-place beta updates, plus strict `no INTERNET` / `no RECORD_AUDIO` checks.

---

## Upstream Baseline (VoxNexusAI/voxnexus-mt-android)

The sections below describe the upstream `VoxNexusAI/voxnexus-mt-android` repository prior to the SkimLingo fork and cleanup. Upstream ASR/speech-input and microphone features are not included in SkimLingo.

### 0.1.0 - 2026-11-26 (Upstream Demo App)

- Offline text translation between the languages of the loaded `voxnexus-mt` model with streaming output, `Stop`, copy/paste, and engine timings.
- System file picker model import, Song-dynasty light/dark styling, and About/Open-source licenses attribution (including `LICENSE`, `NOTICE`, `GEMMA_TERMS`, and upstream ggml/llama.cpp notices).
- Engine: `voxnexus-mt.cpp` 0.1.0, seven `arm64` ggml CPU variants with 16 KB page alignment, and CycloneDX SBOM release tooling (`tools/release/sbom.py`).

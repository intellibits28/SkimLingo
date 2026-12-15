# Changelog

## Unreleased

- Versioned EPUB translation cache (`TranslationCacheKeys.CHUNKING_VERSION = 2`) so segments
  translated under legacy `180`-char chunking retranslate cleanly under the `640`-char budget
  when re-run, while preserving manually `EDITED` segments and glossary invalidation behavior.
- Realigned `README.md` and `CHANGELOG.md` with the current SkimLingo feature set and separated
  upstream baseline notes cleanly.

## 0.2.0-beta.1 - 2026-12-15

First public SkimLingo beta prerelease (`ai.skimlingo.app`).

- **Text & Reflowable EPUB Pipeline (M1-M4):** Offline single-text translation plus DRM-free
  reflowable EPUB intake/validation, package/TOC parsing, inline `X<TYPE><N>X` placeholder
  protection, deterministic `<book>_<lang>_bilingual.epub` and `<book>_<lang>.epub` exports,
  heading-driven OPF/TOC updates, and conditional SIL OFL `Noto Sans Myanmar` embedding when
  targeting Burmese (`my`).
- **Long-Run Reliability (M3):** Room persistence (`book_jobs`, `segment_states`,
  `translation_cache`, `glossary_entries`), cross-restart resume, `BookTranslationService`
  (`dataSync` foreground notification with `Pause` / `Resume` / `Stop`), `PowerManager` thermal
  cooldown auto-pause, battery/charger advisory, and rolling ETA.
- **Chunking, Glossary, QA & Integrity (M5-M6 + Follow-up):**
  - Raised plain-block chunk budget to `640` chars with bounded multi-level adaptive sub-chunk
    recovery (`80`-char floor).
  - Per-pair glossary with proper-noun candidate scanner, `XNAME<N>X` placeholder + post-replace
    protection, and SAF JSON import/export (`GlossaryJsonCodec`).
  - Stylistic single plain-text fallback retry (preserving strict `<a href>` checks), 9 QA flag
    reasons, flagged-included export semantics, and Review queue with per-flag bulk accept.
  - GGUF import & reload SHA-256 verification (`ModelIntegrityVerifier`) and portrait UI fixes
    (`HomeScreen` top bar and `EpubScreen` book action buttons).
- **CI & Beta Upgrades:** Persistent CI debug keystore signing and monotonic `GITHUB_RUN_NUMBER`
  `versionCode` for in-place beta updates, plus strict `no INTERNET` / `no RECORD_AUDIO` checks.

---

## Upstream Baseline (VoxNexusAI/voxnexus-mt-android)

The sections below describe the upstream `VoxNexusAI/voxnexus-mt-android` repository prior to the
SkimLingo fork and cleanup. Upstream ASR/speech-input and microphone features are not included in
SkimLingo.

### 0.1.0 - 2026-11-26 (Upstream Demo App)

- Offline text translation between the languages of the loaded `voxnexus-mt` model with streaming
  output, `Stop`, copy/paste, and engine timings.
- System file picker model import, Song-dynasty light/dark styling, and About/Open-source licenses
  attribution (including `LICENSE`, `NOTICE`, `GEMMA_TERMS`, and upstream ggml/llama.cpp notices).
- Engine: `voxnexus-mt.cpp` 0.1.0, seven `arm64` ggml CPU variants with 16 KB page alignment, and
  CycloneDX SBOM release tooling (`tools/release/sbom.py`).

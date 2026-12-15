# SkimLingo

Personal, lightweight, offline Android text and reflowable EPUB translator based on
VoxNexus-MT-0.6B (`ai.skimlingo.app`, forked from `VoxNexusAI/voxnexus-mt-android`, MIT).

## Current Scope (M1-M6 + M6 Follow-up)

- **Identity & Privacy (`M1`):** App label `SkimLingo` (`applicationId = "ai.skimlingo.app"`,
  `minSdk = 28`, `targetSdk = 36`, ABI `arm64-v8a`), no `INTERNET` or `RECORD_AUDIO`
  permissions, no bundled `.gguf` weights in CI APKs or Git, and About screen preserving
  `LICENSE` / `NOTICE` / `GEMMA_TERMS` and "Powered by VoxNexus".
- **User Model Import & Integrity (`M1` + `M6 Follow-up`):** SAF document picker import from
  user-acquired GGUF files (`https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF`)
  with four-byte GGUF header check and SHA-256 verification (`ModelIntegrityVerifier`,
  persisted in `imported.json` with legacy metadata compatibility).
- **Text & Multiline Translation (`M1`):** Single-text and multiline document workflow on a
  single-threaded `Translator.ENGINE` dispatcher, with target language filtered to Burmese (`my`)
  or English (`en`) when supported by the loaded model.
- **Reflowable EPUB Pipeline (`M2`):**
  - Safe archive intake & validation (`<= 50 MiB` compressed, `<= 150 MiB` uncompressed,
    `<= 2,000` entries, `<= 10 MiB` binary / `<= 2 MiB` XML entry caps, zip-bomb ratio guard,
    `64 MiB` free-space margin, path-traversal/duplicate/XXE protection, and strict rejection
    of DRM/encrypted or `pre-paginated` fixed-layout EPUBs).
  - Package/spine/TOC (`nav.xhtml` & `NCX`) parsing, `X<TYPE><N>X` inline placeholders, and
    reconstructed `BILINGUAL` / `TRANSLATION_ONLY` export with `mimetype` stored first.
- **Long-Run Reliability (`M3`):** Room persistence (`book_jobs`, `segment_states`,
  `translation_cache`, `glossary_entries`) for cross-restart resume and hash-cache hits,
  `BookTranslationService` (`foregroundServiceType="dataSync"`, `POST_NOTIFICATIONS` on Android 13+)
  with Pause/Resume/Stop notification controls, `PowerManager` thermal pause/cooldown, battery/charger
  advisory, and rolling ETA.
- **Chunking Budget & Recovery (`M2` + `M6 Follow-up`):** `640`-character plain-block chunk
  budget (`DEFAULT_PLAIN_BLOCK_CHAR_BUDGET = 640`) with bounded multi-level adaptive sub-chunk
  recovery (`MAX_ADAPTIVE_SUBCHUNK_DEPTH = 3`, floor `MIN_ADAPTIVE_SUBCHUNK_CHARS = 80`) when a
  chunk hits `OUTPUT_TRUNCATED`.
- **Export Polish & Burmese Typography (`M4`):** Deterministic output names
  (`<base>_<lang>_bilingual.epub` / `<base>_<lang>.epub`), conditional SIL OFL
  `Noto Sans Myanmar` font + `@font-face` / `.skimlingo-tr` CSS embedding when `target == "my"`,
  and OPF `dc:title` / `dc:language` plus heading-driven `nav.xhtml` / `NCX` updates.
- **Inline Fallback, QA & Review Semantics (`M5` + Export Semantics Fix):** Single stylistic
  plain-text retry (`INLINE_MARKUP_DROPPED` warning, while strict `<a href>` link mismatch
  still fails/keeps original), 9 typed `QaFlagReason` checks (`EMPTY_OR_TOO_SHORT`,
  `SOURCE_SCRIPT_BLEED`, `NUMBER_MISMATCH`, `BURMESE_REGISTER_MIX`, `PLACEHOLDER_INTEGRITY`,
  `REPETITION_LOOP`, `NON_UNICODE_ZAWGYI`, `INLINE_MARKUP_DROPPED`, `GLOSSARY_TOKEN_DROPPED`),
  flagged-included export semantics (fallback to source only on failed/empty/missing segments),
  and Review UI with per-flag bulk accept, edit, and re-translate.
- **Placeholder Glossary & UI Polish (`M6`):** Per-pair glossary using `XNAME<N>X` placeholder
  substitution + post-replacement (keeping raw Burmese out of source prompts), proper-noun
  candidate scanner, RFC-8259 JSON export/import via SAF (`GlossaryJsonCodec`), and responsive
  portrait UI polish (`HomeScreen` wordmark sizing and `Close book` `FlowRow`).
- **Build & Known Localization Constraint:** GitHub Actions CI builds debug/release APKs without
  bundled models (`-PvoxnexusMt.model=`), signs debug builds persistently with monotonic
  `GITHUB_RUN_NUMBER` `versionCode` for in-place beta upgrades, and enforces `ASCII-only` docs/code
  plus `tools/brand/make_brand.py --res app/src/main/res --check`. Burmese UI strings under
  `app/src/main/res/values-my/strings.xml` are not yet added because `song_serif.otf` currently lacks
  Myanmar glyphs.

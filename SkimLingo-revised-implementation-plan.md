# SkimLingo Revised Implementation Plan (M1-M6)

- **Document Status:** Updated for M3-M6 execution planning on top of verified M1 + M2 baseline
- **Repository:** `/data/data/com.termux/files/home/play-ground/SkimLingo/SkimLingo`
- **Branch / Verified Baseline HEAD:** `main` at `2099c46eb7fee67900ea94e436d7306c0fff71ee` (`2099c46`, synchronized with `origin/main`)
- **App Identity:** `applicationId = "ai.skimlingo.app"`, `namespace = "ai.voxnexus.mt.demo"`, `minSdk = 28`, `targetSdk = 36`, `compileSdk = 37.1`, ABI `arm64-v8a`
- **ASCII Policy:** Strictly ASCII-only in all tracked repository code and documentation (`.github/workflows/ci.yml` check); non-ASCII script examples in this plan use `\uXXXX` escapes.

---

## 1. Product Boundary & Engine Constraints

1. **Offline-First Translation App:** SkimLingo translates plain text and reflowable EPUB books locally on Android (`arm64-v8a`) using user-imported GGUF weights (`https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF`).
2. **Engine Constraints (`VoxNexus-MT-0.6B Q4_0`):**
   - Effective per-call budget: ~512 input tokens / ~512 output tokens.
   - Single-threaded native inference serialized via `Translator.ENGINE` + `Mutex` (no concurrent calls to native llama.cpp / JNI handles).
   - Burmese UTF-8 subword tokens expand heavily compared to English characters; long English paragraphs can exceed the ~512-token output ceiling unless conservatively chunked (currently `DEFAULT_PLAIN_BLOCK_CHAR_BUDGET = 240` chars for plain blocks).
3. **Practical Translation Quality Invariants (from Phase 0 validation):**
   - **Paragraph-level translation:** Never break a sentence blindly mid-clause when sentence grouping fits the budget; register and pronoun consistency degrade on isolated fragments.
   - **Inline markup survival:** `X<TYPE><N>X` uppercase tokens (`XB1X`, `XI1X`, `XA1X`, `XSUP1X`, `XSUB1X`) survive inference better than XML/HTML tags or lowercase tokens (`xb1x`).
   - **Glossary injection:** Pre-replacing proper nouns into Burmese before inference causes duplication or dropped phrases; only `XNAME1X`-style ASCII placeholder + post-replacement (Method B+C) is safe.
4. **Hard Exclusions & Security Rules:**
   - Do **not** bundle `.gguf` weights inside the APK, add background in-app model downloaders, or add `INTERNET` / `RECORD_AUDIO` permissions.
   - Do **not** add DRM circumvention/decryption (`META-INF/encryption.xml` and `rights.xml` remain strictly rejected).
   - Do **not** support `pre-paginated` fixed-layout EPUBs in M2-M6 (text-first reflowable EPUBs only; avoid heavy full-book reader/DOM rendering engines).
   - Keep `tools/brand/make_brand.py --res app/src/main/res --check` green: any new glyph in `values*/strings.xml` would violate `song_serif.otf` font subsetting unless handled consistently or excluded cleanly per repo font rules.

---

## 2. Verified Completed Baseline (M1 & M2)

### M1 / M1.1 -- Offline Engine, Brand Identity & Text Workflow
- Rebranded Android application (`ai.skimlingo.app`, no `INTERNET` / `RECORD_AUDIO`, no bundled GGUF), SAF GGUF model import (`ModelStore.kt`), and default download reference link (`Links.kt`, `HomeScreen.kt`, `AboutScreen.kt`, `cc38e6e`).
- Single-text UI + Stage 1A multiline document workflow (`TextInputAdapter`, `TextOutputAdapter`, `TextTranslationCoordinator`).

### M2 -- EPUB Foundation & End-to-End Foreground Pipeline (`c68f3d9` .. `2099c46`)
- **Stage 0 (`c68f3d9`):** Frozen shared contracts under `document/` (`DocumentId`, `SourceRevision`, `BlockId`, `LanguagePair`, `ContentBlock`, `TranslationDocument`, `TranslationOutcomeTypes`, `InlineMarkupPolicy`, `EpubArchiveSafetyLimits`, `EpubOutputMode`) and `translation/` (`TranslationProvider`, `DocumentTranslationContract`).
- **Stage 1 (`ff3a909`):** Safe EPUB intake & validation (`EpubIntakeModels`, `EpubPathValidator`, `SafeXmlParser`, `EpubArchiveValidator`, `EpubWorkspaceImporter`, `AndroidEpubIntake`) enforcing:
  - Compressed archive <= `50 MiB`, uncompressed total <= `150 MiB`, single binary entry <= `10 MiB`, XML/OPF/NCX/CSS entry <= `2 MiB`, max `2,000` entries, zip-bomb guard (`> 1 MiB` & `> 100:1`), free-space safety margin `64 MiB`.
  - Path traversal / duplicate normalized path / XXE / external DTD rejection.
  - Rejection of `rendition:layout = pre-paginated`, `META-INF/encryption.xml`, and `rights.xml`.
- **Stage 2 (`5509a18`):** Package parsing & content extraction (`EpubContentXmlParser`, `EpubPackageParser`, `XhtmlBlockExtractor`, `EpubInputAdapter`) with EPUB 3 `nav.xhtml` + EPUB 2 `NCX` chapter labels, spine ordering, `<script>`/`<style>`/`<svg>` skipping, and `X<TYPE><N>X` inline placeholders.
- **Stage 3 (`b4785e4`):** Provider-neutral orchestration (`VoxNexusTranslationProvider`, `TextSegmenter`, `SequentialDocumentTranslator`) isolating `NativeResult` / `VoxNexusMtException` inside `engine/`.
- **Stage 4 (`226b5e1`):** Reconstruction & export (`EpubReconstructionModels`, `SafeXmlSerializer`, `InlinePlaceholderRestorer`, `XhtmlChapterReconstructor`, `OpfAndTocUpdater`, `EpubArchivePackager`, `EpubOutputAdapter`, `AndroidEpubExporter`) supporting `BILINGUAL` and `TRANSLATION_ONLY`, OPF `dc:language`, `nav.xhtml`/`NCX` label updates when provided, `.skimlingo-tr` CSS, and `mimetype` first (`STORED` + CRC32).
- **Stage 5 (`360c785`, `3856190`):** Foreground EPUB UI & SAF integration (`EpubTranslationPipeline`, `EpubSessionController`, `EpubUiState`, `EpubScreen`, `HomeScreen` EPUB entry, `MainActivity`, `TranslateViewModel`, `UiText`, `strings.xml` lint fix).
- **Long Plain-Block Chunking (`2099c46`):** Conservative `DEFAULT_PLAIN_BLOCK_CHAR_BUDGET = 240` sentence-level chunking + hard split fallback for plain blocks without `X<TYPE><N>X` placeholders, while preserving single-block placeholder verification (`verifyExactOncePlaceholders`) on markup blocks and `BlockErrorPolicy.CONTINUE_NEXT_BLOCK`.
- **Verification Status:** 14 pure-JVM test suites (80 tests) passing; `:app:lintDebug`, `:app:assembleDebug`, `:app:assembleRelease`, and CI repo hygiene checks verified.

---

## 3. Current Architecture & Module Boundaries

Under `app/src/main/java/ai/voxnexus/mt/demo/`:
- `document/` (+ `document/adapter/`, `document/text/`): Pure Kotlin/stdlib contracts only. Zero Android, EPUB, engine, UI, Room, or WorkManager dependencies.
- `translation/`: Depends only on `document/` + coroutines/stdlib. Provider-neutral orchestration (`SequentialDocumentTranslator`, `TextSegmenter`).
- `epub/`: Depends on `document/` and `translation/` (+ Android SAF in `AndroidEpubIntake` and `AndroidEpubExporter` only). **Zero imports** from `engine.*`, `document.text.*`, `ui.*`, `androidx.room.*`, or `androidx.work.*`.
- `engine/` & `model/`: Wraps `NativeBackend` behind `VoxNexusTranslationProvider` on `Translator.ENGINE` and manages SAF GGUF storage (`ModelStore`).
- `ui/`: Jetpack Compose UI, view models, foreground controllers (`TranslateViewModel`, `EpubSessionController`), and screen state.

**M3-M6 Planned Package Additions (Preserving Existing Layering):**
- `persistence/` (or `data/`): Room entities, DAOs, database migration, and translation segment/cache repository (M3). Depends on `document/` IDs/hashes only; never imported by `document/` or pure-JVM domain logic inside `translation/`.
- `service/`: Foreground Service + notification progress & thermal/battery guard coordinator (M3). Calls into `translation/` and `persistence/`, never leaks Android `Service` types into `document/` or `translation/`.
- `qa/`: Pure-Kotlin automated QA rules engine + diagnostic types (M5), tested on pure JVM without Android dependencies.
- `glossary/`: Pure-Kotlin glossary model, `XNAME1X` placeholder pre/post processor, proper-noun scanner, and JSON serializer (M6), tested on pure JVM.

---

## 4. Phased Roadmap: M3 -- M6

### M3 -- Long-Run Reliability, Resume, & Thermal/Battery Guard

**Goal:** Make multi-chapter and full-book translations resilient to screen-off, app switches, thermal throttling, battery drain, and process death without re-translating already-completed blocks.

1. **Room DB Persistence & Hash Cache (M3.1):**
   - Persist `BookJobEntity` (book URI/hash, source/target language, selected chapters, output mode, created/updated timestamps, terminal/active state) and `SegmentStateEntity` keyed by `(jobId, blockId)`.
   - Segment lifecycle statuses: `pending`, `done`, `failed`, `flagged`, `edited`.
   - Store `sourceHash = sha256(normalizedSourceText + "|" + sourceLang + "|" + targetLang)` cache table (`TranslationCacheEntity`) so re-runs, retries, or identical repeated headers reuse prior `done`/`edited` translations without invoking the LLM.
   - Rehydrate `existingRecords: Map<BlockId, TranslationRecord>` into `DocumentTranslationOptions` when resuming so `SequentialDocumentTranslator` skips `done` and `edited` blocks cleanly.
2. **Foreground Service & Notification Progress (M3.2):**
   - Introduce `BookTranslationService` (`foregroundServiceType="dataSync"` or `"shortService"`? Use `dataSync` with `POST_NOTIFICATIONS` runtime check and `FOREGROUND_SERVICE_DATA_SYNC` declaration complying with `targetSdk = 36` Android 15/16 FGS rules; verify whether `dataSync` 6-hour limit needs clear foreground notification + pause/resume checkpointing).
   - Broadcast progress (`completedBlocks`, `totalBlocks`, active chapter, ETA, thermal/pause status) via `StateFlow` repository shared with `EpubSessionController`.
   - Support Pause, Resume, and Cancel actions from both notification actions and `EpubScreen`.
3. **Thermal Guard, Battery Advisory & ETA (M3.3):**
   - Monitor Android `PowerManager.ThermalStatus` (API 29+, `minSdk = 28` requires guarded fallback on API 28) plus `BatteryManager` charging/level intent.
   - Policy thresholds:
     - `THERMAL_STATUS_SEVERE` or above: pause inference automatically after the current active block/chunk finishes (never kill mid-JNI call), flush Room checkpoint, update notification/UI to "Paused to cool down", and auto-resume only when thermal status drops back to `MODERATE` or `LIGHT` for a cooldown window (e.g., 30-45 seconds).
     - Full-book / >100-block estimate on battery without charger (`!isCharging` or battery < 20%): show a pre-start non-blocking charger advisory dialog with approximate ETA calculated from rolling average ms/block (e.g. `~2.5h, ~45% battery`).
4. **M3 Acceptance Gate:**
   - Pure-JVM tests for Room repository contract adapters / `existingRecords` resume skipping / hash-cache hit reuse / thermal state machine pause-and-resume transitions.
   - Verified `:app:lintDebug` (FGS permissions/types valid for `targetSdk = 36`) and Android instrumentation/manual smoke test simulating pause -> process kill -> resume continuing from next `pending` block without duplicating `done` work.

---

### M4 -- Export Polish & Burmese Reader Support

**Goal:** Ensure exported EPUBs identify themselves clearly in file managers and e-readers, display Burmese typography cleanly on Android readers lacking bundled Myanmar fonts, and expose translated navigation/metadata.

1. **Deterministic Output File Naming (M4.1):**
   - Update SAF suggested filename helper in `ui/` / `epub/`:
     - Target `my` + `BILINGUAL` -> `<baseName>_my_bilingual.epub`
     - Target `my` + `TRANSLATION_ONLY` -> `<baseName>_my.epub`
     - Target `en` + `BILINGUAL` -> `<baseName>_en_bilingual.epub`
     - Target `en` + `TRANSLATION_ONLY` -> `<baseName>_en.epub`
     - Generalized fallback for any other target code `<lang>`: `<baseName>_<lang>_bilingual.epub` / `<baseName>_<lang>.epub`.
2. **Conditional Burmese Font Embedding & CSS (M4.2):**
   - Embed a compact SIL OFL-licensed Myanmar font (e.g., `NotoSansMyanmar-Regular.ttf` stored under `app/src/main/assets/fonts/epub/` + `OFL.txt` / license notice, NOT inside `res/font/` unless checked with `make_brand.py`).
   - Inject font file (`OEBPS/fonts/NotoSansMyanmar-Regular.ttf` or manifest-relative `fonts/...`), `<item>` manifest entry (`media-type="font/ttf"`), and `@font-face` + `.skimlingo-tr { font-family: "Noto Sans Myanmar", sans-serif; }` CSS rule **only when `targetLanguage` is Burmese (`my`)** so English-target EPUBs carry zero extra font bytes.
   - Verify font payload fits comfortably within `EpubArchiveSafetyLimits` (single binary <= `10 MiB`, archive <= `50 MiB`, unique normalized manifest ID & zip path).
3. **OPF Metadata & Heading-Driven TOC Updates (M4.3):**
   - Update `EpubTranslationPipeline` / `OpfAndTocUpdater`:
     - Automatically populate `chapterTitleTranslations` by matching translated `ContentKind.HEADING` blocks to spine chapter IDs / `nav.xhtml` / `NCX` targets (with fallback to translated first heading or preserved original label if untranslated).
     - Update OPF `dc:title` with a clean language suffix: `(\u1019\u103C\u1014\u103A\u1019\u102C\u1018\u102C\u101E\u102C\u1015\u103C\u1014\u103A)` for target `my`, `(English translation)` for target `en`, or `(<lang> translation)` otherwise; update `dc:language` cleanly (`TRANSLATION_ONLY` -> target language; `BILINGUAL` -> preserve primary + ensure target language recorded per Stage 4 contract).
4. **M4 Acceptance Gate:**
   - Pure-JVM tests verifying filename generation, manifest + `@font-face` injection strictly when `targetLanguage == "my"` and omission when `targetLanguage == "en"`, duplicate-entry safety, OPF title suffix + `dc:language`, and automatic `nav.xhtml` / `NCX` label translation from heading blocks.

---

### M5 -- Inline Fallback & Automated QA + Review

**Goal:** Recover gracefully from LLM inline-placeholder drops on stylistic tags, catch common MT failures before EPUB export, and give users a fast review queue to fix or accept flagged segments.

1. **Single Plain-Text Retry for Stylistic Inline Tags (M5.1):**
   - Preserve frozen Stage 0 `InlineMarkupPolicy` distinction:
     - Any block containing link/footnote placeholders (`XA<N>X`, i.e., `<a href>`) MUST remain strict (`FAIL_PRESERVE_ORIGINAL` on placeholder mismatch -- never silently drop links).
     - Blocks containing only stylistic tags (`XB`, `XI`, `XEM`, `XSTRONG`, `XSUP`, `XSUB`): if single-block translation triggers `PLACEHOLDER_MISMATCH`, allow at most **one** automatic retry with stripped plain source text in `SequentialDocumentTranslator`, recording `TranslationWarning.INLINE_MARKUP_DROPPED` and marking the segment `flagged` for optional review.
2. **Automated Pure-JVM QA Engine (`qa/`, M5.2):**
   - Implement deterministic, zero-network checks running automatically after block translation (or before export):
     1. `EMPTY_OR_TOO_SHORT`: empty output or translated length `< 30%` of expected ratio for non-trivial source (`source.length >= 20`).
     2. `SOURCE_SCRIPT_BLEED`: high proportion of source-script words left untranslated (e.g., ASCII Latin runs inside Burmese output excluding allowed `X<TYPE><N>X` tokens and explicit glossary keep-terms).
     3. `NUMBER_MISMATCH`: normalize both Myanmar digits (`\u1040-\u1049`) and ASCII digits (`0-9`) and compare numeric sequences between source and translation.
     4. `BURMESE_REGISTER_MIX`: flag mixing of literary sentence endings (`\u101E\u100A\u103A`, `\u104F`, `\u1019\u100A\u103A`) and colloquial endings (`\u1010\u101A\u103A`, `\u1019\u101A\u103A`, `\u1018\u1030\u1038`) within the same chapter or narrative block when target is `my`.
     5. `PLACEHOLDER_INTEGRITY`: leftover/corrupted `X<TYPE><N>X` or `XNAME<N>X` tokens in final text.
     6. `REPETITION_LOOP`: detect repeated n-gram / phrase loops typical of small-model decoding stalls.
     7. `NON_UNICODE_ZAWGYI`: detect common Zawgyi codepoints/sequences (`\u103B` vs `\u103C` invalid combinations, PUA `U+E000..U+F8FF`, `\u1031` ordering) when target is `my`.
   - Any check failure promotes the segment status in Room to `flagged` with typed `QaFlagReason` + human-readable explanation.
3. **Pre-Export QA Summary & Segment Review UI (M5.3):**
   - On completion (or before export), display QA summary counts (`passed`, `flagged`, `failed`, `edited`) and a filterable Review screen listing flagged/failed segments side-by-side (`sourceText` vs `translatedText` + QA badges).
   - User actions per item: Edit translation text (transitions status to `edited`), Re-translate block, Mark Accepted (`done`), or Keep Original.
   - Exporting `BILINGUAL` or `TRANSLATION_ONLY` uses the latest Room `edited` / `done` text.
4. **M5 Acceptance Gate:**
   - Pure-JVM tests covering all 7 QA rules (true positives and false-positive guards such as normalized Myanmar/ASCII numerals), stylistic `RETRY_PLAIN_TEXT_ONCE_WITH_WARNING` vs `<a>` strict failure, and Review state updates (`flagged` -> `edited` -> exported XHTML).

---

### M6 -- Glossary & UX Polish

**Goal:** Eliminate inconsistent proper-noun/character translations across long books via safe placeholder glossaries, polish bilingual Burmese + English UX, and refine launcher visuals.

1. **Per-Book Glossary with `XNAME<N>X` Placeholders (M6.1):**
   - Store per-book glossary entries (`sourceTerm`, `targetTerm`, optional `variants: List<String>`, `caseSensitive`) scoped to `BookJobEntity`.
   - Pre-translation substitution replaces matched source terms with `XNAME1X`, `XNAME2X`, ... before sending text to `TranslationProvider`; post-translation restores exact `targetTerm` and logs a `GLOSSARY_TOKEN_DROPPED` QA flag if the model drops `XNAME<N>X`.
   - Never inject pre-translated Burmese target terms directly into English source prompts (Phase 0 Method A failure guard).
   - Provide proper-noun candidate scanner (counting capitalized multi-occurrence Latin tokens across selected chapters) + JSON import/export via SAF.
2. **Burmese + English UI Localization & Font-Safe Strings (M6.2):**
   - Audit English and Burmese (`values-my/strings.xml`) UI copy for consistent user guidance across `HomeScreen`, `EpubScreen`, Review screen, Glossary dialog, and Thermal/Battery notices.
   - Verify CI font check (`tools/brand/make_brand.py --res app/src/main/res --check`) stays green whenever adding/updating `values*/strings.xml` (either keep UI strings ASCII/existing subset or explicitly manage `translatable="false"` / `song_serif.otf` policy as approved by Project Owner -- never silently break `make_brand.py --check`).
3. **Adaptive Icon Foreground/Background Refinement (M6.3):**
   - Update Android adaptive icon layers (`mipmap-anydpi-v26/ic_launcher.xml`, `ic_launcher_round.xml`, foreground/background drawables/PNGs) derived cleanly from `skimlingo-icon/icon-1024.png` / `icon-512.png` with safe inset padding so launcher shapes (circle, squircle, rounded square) never clip the SkimLingo emblem.
   - Verify legacy fallback icons and `:app:assembleRelease` APK packaging.
4. **M6 Acceptance Gate:**
   - Pure-JVM tests for glossary `XNAME<N>X` round-trip replacement, variant matching, missing-token QA detection, proper-noun frequency extractor, and JSON serialization round-trip.
   - Full CI check pass (`ASCII-only`, `flake8`, `make_brand.py --check`, `:app:lintDebug`, `:app:testDebugUnitTest`, `:app:assembleDebug`, `:app:assembleRelease`).

---

## 5. Cross-Stage Guardrails & Safety Invariants

1. **Module Isolation:** `document/` and `translation/` stay Android-free and testable on pure JVM (`openjdk-17` on Termux). `epub/` never imports `engine.*`, `document.text.*`, `ui.*`, or `androidx.room.*`.
2. **Thread Safety:** All llama.cpp / JNI calls run exclusively on `Translator.ENGINE` protected by `Mutex`; thermal pauses wait for the active segment/chunk to return cleanly.
3. **Archive & XML Safety:** Keep all Stage 1 limits (`50 MiB` compressed, `150 MiB` uncompressed, `2,000` entries, `10 MiB`/`2 MiB` entry caps, `64 MiB` free space, zip-bomb ratio guard, path-traversal/duplicate check, XXE disabled) intact across M4 export and M6 font/glossary packaging.
4. **Repository Hygiene:** Keep all `.md` and `.kt` files strictly ASCII-only (`grep -n -P '[^\x00-\x7F]'`), avoid committing generated APKs or temporary artifacts, and preserve existing unrelated local setups (`AGENTS.md`, `tools/stage1a-jvm-tests/*`).

---

## 6. Agy & Codex Execution Agreement (Step-by-Step Briefs)

Each stage must be implemented, pure-JVM verified, linted, and committed cleanly in its own scoped commit after Project Owner / Project Orchestrator sign-off:

1. **Next Stage Brief -- M3 (Reliability, Room Resume, FGS, Thermal/Battery):**
   - Sub-step M3.1: Room schema (`BookJobEntity`, `SegmentStateEntity`, `TranslationCacheEntity`), DAOs, and `existingRecords` checkpoint bridge.
   - Sub-step M3.2: Foreground Service (`BookTranslationService`), notification controls, and `EpubSessionController` live progress binding.
   - Sub-step M3.3: `PowerManager` thermal pause/cooldown + battery/charger advisory + rolling ETA.
2. **Following Stage Brief -- M4 (Export Polish & Burmese Reader Support):**
   - Sub-step M4.1: Deterministic output filenames (`_my_bilingual.epub`, `_my.epub`, etc.).
   - Sub-step M4.2: Conditional SIL OFL Myanmar font asset + `@font-face` / `.skimlingo-tr` CSS injection when `target == "my"`.
   - Sub-step M4.3: Automatic heading-to-TOC mapping + OPF `dc:title` suffix & `dc:language`.
3. **Following Stage Brief -- M5 (Inline Fallback, Automated QA & Review UI):**
   - Sub-step M5.1: Single stylistic plain-text retry in `SequentialDocumentTranslator` + `INLINE_MARKUP_DROPPED` flagging (strict `<a>` failure preserved).
   - Sub-step M5.2: Pure-JVM `qa/` engine (7 checks) wired into post-translation pipeline.
   - Sub-step M5.3: Review queue screen (`flagged`/`failed` inspect, edit -> `edited`, accept -> `done`) feeding M4 export.
4. **Final Stage Brief -- M6 (Glossary & UX Polish):**
   - Sub-step M6.1: Pure-JVM `glossary/` (`XNAME<N>X` pre/post + variants + proper-noun scanner + SAF JSON import/export).
   - Sub-step M6.2: Burmese + English UX copy polish aligned with `make_brand.py --check`.
   - Sub-step M6.3: Adaptive icon foreground/background polish and full M1-M6 release verification.

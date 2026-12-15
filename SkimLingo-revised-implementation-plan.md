# SkimLingo Implementation Plan & Status (M1-M6)

- **Document Status:** All planned M1-M6 milestones and M6 audit follow-up items implemented on `main` (realigned with `19c22e9` + pending portrait UI/docs polish)
- **Repository:** `/data/data/com.termux/files/home/play-ground/SkimLingo/SkimLingo`
- **Branch / Latest Pushed Commit:** `main` at `19c22e99bab978a30064435b41b5b0587ca29f58` (`19c22e9`, synchronized with `origin/main`, followed by uncommitted portrait UI and documentation updates)
- **App Identity:** `applicationId = "ai.skimlingo.app"`, `namespace = "ai.voxnexus.mt.demo"`, `minSdk = 28`, `targetSdk = 36`, `compileSdk = 37.1`, ABI `arm64-v8a`
- **ASCII Policy:** Strictly ASCII-only in all tracked repository code and documentation (`.github/workflows/ci.yml` check); non-ASCII script examples in this plan use `\uXXXX` escapes, and user-facing Burmese Unicode beta documentation is stored outside tracked CI-checked docs (`SkimLingo_Beta_User_Guide_MY.md`).

---

## 1. Product Boundary & Engine Constraints

1. **Offline-First Translation App:** SkimLingo translates plain text and reflowable EPUB books locally on Android (`arm64-v8a`) using user-imported GGUF weights (`https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF`).
2. **Engine Constraints (`VoxNexus-MT-0.6B Q4_0`):**
   - Effective per-call budget: ~512 input tokens / ~512 output tokens.
   - Single-threaded native inference serialized via `Translator.ENGINE` + `Mutex` (no concurrent calls to native llama.cpp / JNI handles).
   - Burmese UTF-8 subword tokens expand heavily compared to English characters; long English paragraphs can exceed the ~512-token output ceiling unless chunked safely (`DEFAULT_PLAIN_BLOCK_CHAR_BUDGET = 640` chars with bounded multi-level adaptive sub-chunk recovery up to `MAX_ADAPTIVE_SUBCHUNK_DEPTH = 3`, down to `MIN_ADAPTIVE_SUBCHUNK_CHARS = 80`).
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

- **Module Additions Implemented Across M3-M6:**
  - `persistence/` (`SkimLingoDatabase`, `SkimLingoDao`, `RoomEntities`, `RoomEpubPersistenceStore`, `EpubPersistenceCoordinator`): Room entities (`book_jobs`, `segment_states`, `translation_cache`, `glossary_entries`), schema migrations, and cache/resume orchestration.
  - `service/` (`BookTranslationService`, `BookTranslationNotificationModels`, `AndroidBookTranslationServiceHost`): Foreground service (`dataSync`) with live notification controls (`Pause` / `Resume` / `Stop`).
  - `qa/` (`TranslationQaEvaluator`): Pure-Kotlin automated QA evaluator with 9 typed `QaFlagReason` checks.
  - `glossary/` (`GlossaryModels`, `GlossaryProcessor`, `GlossaryTranslationProvider`, `ProperNounScanner`, `GlossaryJsonCodec`): Pure-Kotlin `XNAME<N>X` placeholder pre/post processor, proper-noun scanner, and RFC-8259 JSON export/import codec.
  - `model/` (`ModelIntegrityVerifier`, `ModelStore`): GGUF header + SHA-256 verification and atomic import storage.

---

## 4. Phased Implementation Status: M3 -- M6

### M3 -- Long-Run Reliability, Resume, & Thermal/Battery Guard (`a85b3d2` .. `bedca52`, Implemented)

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

### M4 -- Export Polish & Burmese Reader Support (`acfb582`, Implemented)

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

### M5 -- Inline Fallback & Automated QA + Review (`a143e6c` & `f1986cc`, Implemented)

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
   - Export must include translations for all translated, edited, and QA-flagged segments, falling back to original source text only for failed, empty, or missing translations (`f1986cc`), with Review screen bulk-accept grouped by `QaFlagReason`.

---

### M6 -- Glossary, Chunking/Integrity Follow-up & UX Polish (`79e860b`, `db58fa6`, `19c22e9` + pending UI/docs polish)

**Implemented (`79e860b`, `db58fa6`, `19c22e9`):**

1. **Per-Book Glossary with `XNAME<N>X` Placeholders (`M6.1`):**
   - Stored `glossary_entries` in Room (`SkimLingoDatabase` migration) keyed cleanly per language pair, integrated into `translation_cache` version/signature invalidation and flagged-segment rehydration.
   - Added `GlossaryProcessor` (`XNAME1X` substitution + post-replacement without leaking raw Burmese into source prompts), `ProperNounScanner`, `GlossaryJsonCodec` (RFC-8259 JSON export/import via SAF `OpenDocument` / `CreateDocument`), and `EpubGlossaryScreen`.
2. **Long Plain-Block Chunking & GGUF Integrity Follow-up (`19c22e9`):**
   - Raised `DEFAULT_PLAIN_BLOCK_CHAR_BUDGET` to `640` chars with bounded multi-level adaptive sub-chunk recovery (`MAX_ADAPTIVE_SUBCHUNK_DEPTH = 3`, floor `MIN_ADAPTIVE_SUBCHUNK_CHARS = 80`) in `SequentialDocumentTranslator`.
   - Added `ModelIntegrityVerifier` (`ModelStore.import` computes/persists `"sha256"` in `imported.json`, verifies optional expected digest and reload integrity with `ModelException(Kind.DAMAGED)`, while preserving legacy `imported.json` compatibility).
3. **Portrait & Release Signing Polish (`de900a9` + pending UI/docs):**
   - Configured persistent CI debug keystore injection and monotonic `GITHUB_RUN_NUMBER` `versionCode` in `.github/workflows/ci.yml`, `.github/workflows/skimlingo-m1-apk.yml`, and `app/build.gradle.kts` (`de900a9`).
   - Added responsive portrait `TopBar` sizing (`HomeScreen.kt`), single-line `VoxCompactButton` ellipsis guard, `FlowRow` button wrapping for `Open another EPUB` / `Close book` (`EpubScreen.kt`), and realigned docs (`SKIMLINGO.md`, `docs/architecture.md`, `docs/BETA_USER_GUIDE.md`).

**Deferred / Post-Beta Items (Tracked Explicit Scope):**
- `app/src/main/res/values-my/strings.xml`: Intentionally deferred because `tools/brand/make_brand.py --res app/src/main/res --check` verifies every `values*/strings.xml` character against `app/src/main/res/font/song_serif.otf` (which currently lacks Myanmar glyphs).
- Adaptive icon refinement (`M6.3`) and release keystore provisioning (`VNMT_KEYSTORE_*`) if publishing a non-debug signed release APK alongside `skimlingo-m1-debug-apk`.

---

## 5. Cross-Stage Guardrails & Safety Invariants

1. **Module Isolation:** `document/` and `translation/` stay Android-free and testable on pure JVM (`openjdk-17` on Termux). `epub/` never imports `engine.*`, `document.text.*`, `ui.*`, or `androidx.room.*`.
2. **Thread Safety:** All llama.cpp / JNI calls run exclusively on `Translator.ENGINE` protected by `Mutex`; thermal pauses wait for the active segment/chunk to return cleanly.
3. **Archive & XML Safety:** Keep all Stage 1 limits (`50 MiB` compressed, `150 MiB` uncompressed, `2,000` entries, `10 MiB`/`2 MiB` entry caps, `64 MiB` free space, zip-bomb ratio guard, path-traversal/duplicate check, XXE disabled) intact across M4 export and M6 font/glossary packaging.
4. **Repository Hygiene:** Keep all `.md` and `.kt` files strictly ASCII-only (`grep -n -P '[^\x00-\x7F]'`), avoid committing generated APKs or temporary artifacts, and preserve existing unrelated local setups (`AGENTS.md`, `tools/stage1a-jvm-tests/*`).

---

## 6. Commit History & Beta Release Readiness

1. **Recent Synchronized Commits on `main`:**
   - `bedca52`: M3 Room DB persistence, FGS (`BookTranslationService`), thermal/battery guard, ETA, and FGS permission CI update.
   - `acfb582`: M4 deterministic filenames, conditional SIL OFL `Noto Sans Myanmar` embedding, and OPF/TOC updates.
   - `a143e6c`: M5 automated QA (`TranslationQaEvaluator`), stylistic fallback retry, and Review UI.
   - `de900a9`: Persistent CI debug keystore signing and monotonic `GITHUB_RUN_NUMBER` `versionCode`.
   - `f1986cc`: Flagged-included EPUB export semantics and Review bulk accept by flag reason.
   - `79e860b` & `db58fa6`: M6 `XNAME<N>X` placeholder glossary, proper-noun scanner, EPUB reader/UI polish, and UI test split.
   - `19c22e9`: `640`-char plain-block budget + bounded multi-level adaptive sub-chunk recovery, glossary JSON export/import, and GGUF SHA-256 integrity verification.
2. **Next Release Preparation:**
   - Commit the verified portrait UI fixes (`VoxCompactButton.kt`, `HomeScreen.kt`, `EpubScreen.kt`, `BookUiScreenTest.kt`, `ScreensTest.kt`) and realigned documentation (`SKIMLINGO.md`, `SkimLingo-revised-implementation-plan.md`, `docs/architecture.md`, `docs/BETA_USER_GUIDE.md`), push `main`, verify green GitHub Actions CI + `skimlingo-m1-debug-apk`, and attach `SkimLingo_Beta_User_Guide_MY.md` to the GitHub beta release if desired.

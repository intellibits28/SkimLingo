# Architecture

```text
Compose UI (ui/screens)          Session & ViewModel            Domain, Pipeline & Storage
Home, LanguagePicker,            TranslateViewModel             DocumentTranslationContract
About, Licenses,                 EpubSessionController  ---->   SequentialDocumentTranslator
EpubScreen, EpubReviewScreen,    EpubSessionRuntime             EpubTranslationPipeline
EpubGlossaryScreen                                                   |
       |                                 |                           v
       v                                 v                    qa/ (TranslationQaEvaluator)
BookTranslationService <---- BookTranslationBridge           glossary/ (XNAME<N>X, JSON)
(dataSync FGS + controls)    SkimLingoDatabase (Room)        epub/ (Intake, Extract, Export)
                                                                     |
                                                                     v
EngineRepository ---- ModelStore (+ ModelIntegrityVerifier)    VoxNexusTranslationProvider
       |                                                             |
       +-------------------- Translator (Mutex) <--------------------+
                                   |
                          TranslationBackend / JNI (voxnexus-mt.cpp / ggml)
```

## Module Boundaries

Under `app/src/main/java/ai/voxnexus/mt/demo/`:

- `document/` (`document/text/`): Pure-Kotlin frozen Stage 0 contracts (`TranslationDocument`,
  `ContentBlock`, `TranslationOutcomeTypes`, `InlineMarkupPolicy`, `EpubArchiveSafetyLimits`,
  `EpubOutputMode`). Zero Android, EPUB, engine, UI, or Room dependencies.
- `translation/`: Pure-Kotlin sequential orchestration (`SequentialDocumentTranslator`,
  `TextSegmenter`, `TranslationProvider`, `DocumentTranslationContract`). Depends only on
  `document/` and coroutines/stdlib.
- `epub/`: Reflowable EPUB intake (`EpubArchiveValidator`, `EpubWorkspaceImporter`, `SafeXmlParser`,
  `EpubPathValidator`, `AndroidEpubIntake`), package/XHTML extraction (`EpubPackageParser`,
  `EpubContentXmlParser`, `XhtmlBlockExtractor`, `EpubInputAdapter`), reconstruction & export
  (`XhtmlChapterReconstructor`, `InlinePlaceholderRestorer`, `OpfAndTocUpdater`,
  `EpubArchivePackager`, `SafeXmlSerializer`, `EpubOutputAdapter`, `AndroidEpubExporter`), and
  pipeline wiring (`EpubTranslationPipeline`). Depends only on `document/`, `translation/`, `qa/`,
  and Android SAF wrappers (`AndroidEpubIntake`, `AndroidEpubExporter`); zero imports from `engine.*`,
  `ui.*`, `androidx.room.*`, or `androidx.work.*`.
- `qa/`: Pure-Kotlin deterministic QA evaluator (`TranslationQaEvaluator`) with 9 typed
  `QaFlagReason` values (`EMPTY_OR_TOO_SHORT`, `SOURCE_SCRIPT_BLEED`, `NUMBER_MISMATCH`,
  `BURMESE_REGISTER_MIX`, `PLACEHOLDER_INTEGRITY`, `REPETITION_LOOP`, `NON_UNICODE_ZAWGYI`,
  `INLINE_MARKUP_DROPPED`, `GLOSSARY_TOKEN_DROPPED`).
- `glossary/`: Pure-Kotlin `GlossaryModels`, `GlossaryProcessor` (`XNAME<N>X` pre-translation
  placeholder protection and post-translation restoration), `GlossaryTranslationProvider`,
  `ProperNounScanner`, and `GlossaryJsonCodec` (RFC-8259 JSON, `SCHEMA_VERSION = 1`,
  `MAX_JSON_BYTES = 1 MiB`, `MAX_ENTRIES = 2_000`, zero `org.json` or Android imports).
- `persistence/`: Room database (`SkimLingoDatabase`, `SkimLingoDao`, `EpubPersistenceCoordinator`)
  with tables `book_jobs`, `segment_states`, `translation_cache`, and `glossary_entries`.
- `service/`: `BookTranslationService` (`foregroundServiceType="dataSync"`), notification channel &
  controls (`Pause` / `Resume` / `Stop`), and bridge state synchronization.
- `engine/` & `model/`: JNI wrapper (`NativeBridge`), single-threaded dispatcher (`Translator`),
  `VoxNexusTranslationProvider`, repository lifecycle (`EngineRepository`), SAF GGUF storage
  (`ModelStore`), and `ModelIntegrityVerifier`.
- `ui/`: Compose screens (`HomeScreen`, `EpubScreen`, `EpubReviewScreen`, `EpubGlossaryScreen`,
  `LanguagePickerScreen`, `AboutScreen`, `LicensesScreen`), `TranslateViewModel`,
  `EpubSessionController`, `DeviceHealthMonitor` / `AndroidDeviceHealthMonitor`.

## Native Build and JNI Bridge

`app/src/main/cpp/CMakeLists.txt` builds `third_party/voxnexus-mt.cpp` (`voxnexus_mt_jni` and
seven `arm64-v8a` ggml CPU variants selected at runtime) with 16 KB page alignment. `NativeBridge.kt`
converts text using explicit UTF-8 byte arrays and routes native model/inference errors to
`VoxNexusMtException`, isolated behind `VoxNexusTranslationProvider` so `NativeResult` and
native exceptions never leak into `translation/` or `epub/`.

## Translation & Chunking Pipeline

- **Line & Block Orchestration:** All inference calls run sequentially on `Translator.ENGINE`
  protected by a mutex. Blank lines remain structural separators; non-blank blocks map 1:1 to
  `ContentBlock` in canonical document/spine order.
- **Plain-Block Budget & Adaptive Recovery:** Plain blocks without `X<TYPE><N>X` placeholders are
  budgeted at `DEFAULT_PLAIN_BLOCK_CHAR_BUDGET = 640` characters along sentence/clause boundaries.
  If a plain chunk returns `TranslationFailureKind.OUTPUT_TRUNCATED`, `SequentialDocumentTranslator`
  runs bounded recursive sub-chunk recovery (`MAX_ADAPTIVE_SUBCHUNK_DEPTH = 3`, down to
  `MIN_ADAPTIVE_SUBCHUNK_CHARS = 80`) before marking a block `FAILED`.
- **Inline Markup Policy:** `InlineMarkupPolicy` (`XB<N>X`, `XI<N>X`, `XEM<N>X`, `XSTRONG<N>X`,
  `XA<N>X`, `XSUP<N>X`, `XSUB<N>X`) protects inline HTML inside XHTML paragraphs. Link placeholders
  (`XA<N>X` / `<a href>`) remain strict on mismatch (`PLACEHOLDER_MISMATCH` fails and preserves source);
  stylistic-only blocks retry once as plain text and emit `TranslationWarning.INLINE_MARKUP_DROPPED`.
- **Glossary Substitution:** Matching active glossary terms (longest/earliest non-overlapping)
  are protected with `XNAME<N>X` before inference and restored with target strings afterward, avoiding
  raw Burmese injections inside source-language prompts. Glossary version/signature changes
  participate in cache invalidation and affected-segment rehydration.

## Export Semantics, QA & Reader Polish

- **Flagged-Included Export:** QA flags warn users in `EpubReviewScreen` rather than discarding valid
  translations. `EpubOutputAdapter` exports translations for every translated/flagged/edited segment
  and falls back to original source text only when a segment is failed, empty, or missing.
- **Review Screen Actions:** Users can filter issues, edit text (`EDITED`), re-translate, keep
  original, mark individual segments done, or bulk-accept all segments matching a selected
  `QaFlagReason`.
- **M4 Formatting & Burmese Font:** Export filenames follow `<base>_<targetLang>_bilingual.epub` and
  `<base>_<targetLang>.epub`. When `targetLanguage == "my"`, the packager embeds SIL OFL
  `NotoSansMyanmar-Regular.ttf` (`app/src/main/assets/fonts/epub/`), `@font-face`, and `.skimlingo-tr`
  CSS rules, and updates OPF `dc:title`, `dc:language`, and `nav.xhtml` / `NCX` labels.

## Model Import & Integrity

`ModelStore.kt` checks for a debug-only pushed model (disabled in release builds), then an imported
model in app-private storage, then an optional build-time asset. On SAF import, `ModelStore` checks
free space (64 MiB margin), verifies the 4-byte GGUF magic header, computes SHA-256 via
`ModelIntegrityVerifier`, verifies an optional expected digest (throwing `ModelException(Kind.DAMAGED)`
on mismatch), writes atomically, and persists `"sha256"` in `imported.json`. On subsequent launches,
`importedModel()` re-verifies SHA-256 and GGUF header (preserving compatibility with legacy
`imported.json` entries that lack `"sha256"`). `EngineRepository` logs `sha256_prefix` in
`VNMT_READY`.

## CI, Signing, Permissions & Testing

- **Permissions:** Manifest declares no `INTERNET` and no `RECORD_AUDIO`; M3 adds only
  `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, and `POST_NOTIFICATIONS`. Both CI
  workflows strictly assert `INTERNET` and `RECORD_AUDIO` remain absent.
- **Persistent Debug Signing:** GitHub Actions injects `DEBUG_KEYSTORE_BASE64`,
  `DEBUG_KEYSTORE_PASSWORD`, `DEBUG_KEY_ALIAS`, and `DEBUG_KEY_PASSWORD` secrets plus
  `GITHUB_RUN_NUMBER`-derived monotonic `versionCode` so consecutive beta APKs upgrade in place.
- **CI Hygiene Constraints:** All tracked `.kt` and `.md` files must remain strictly ASCII-only, and
  `tools/brand/make_brand.py --res app/src/main/res --check` verifies all strings under
  `values*/strings.xml` against `song_serif.otf` (which currently lacks Myanmar glyphs, so
  `values-my/strings.xml` is deferred). Release APK builds generate a CycloneDX SBOM via
  `tools/release/sbom.py`.
- **Test Hook:** Debug builds still support
  `am start -n ai.skimlingo.app/ai.voxnexus.mt.demo.MainActivity --es vnmt.cases <file>`.

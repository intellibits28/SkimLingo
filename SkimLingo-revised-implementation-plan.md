# SkimLingo - revised implementation plan (M1 -> first usable EPUB)

**Prepared:** 2026-12-11
**Basis:** `voxnexus-epub-mvp-design.md`, `skimlingo-m1-handoff-prompt.md`, `skimlingo-phase0-test-kit.md`, plus a read-only inspection of `intellibits28/SkimLingo` on its `main` branch.
**Purpose:** a deliberately small, phone-first offline translator for novels, articles and text-first e-books. It produces an EPUB for reading in an external reader. It is not an EPUB editor, reader, publishing tool or technical-book preservation system.

---

## 1. Product boundary

### Keep

- Android, arm64, offline inference with the imported VoxNexus GGUF.
- Myanmar or English as the target language; source language selected from the model's supported languages.
- EPUB as the first full book format.
- Preserve the original book file. Work on a private copy and export a new file.
- Paragraph-first translation. Preserve chapter order and basic reading structure.
- Default bilingual output: original paragraph followed by its translation. Offer translation-only as a simple setting.
- Let the user select one chapter first, then translate the whole book.
- Export a standard EPUB that opens in an external reader.

### Explicitly defer

- PDF, OCR, DOCX, MOBI, AZW3, KFX and DRM removal.
- In-app reading, cloud services, accounts, sync, publishing and collaboration.
- Advanced glossary management, automatic character-name extraction, QA dashboards, manual review editor, translation memory across books.
- Exact preservation of complex layouts, mathematical notation, intricate tables, SVG, scripted content or fixed-layout EPUBs.
- Automatic language detection. Read OPF `dc:language` as a suggestion and let the user correct it.

### Input formats: keep the pipeline narrow

The attached design specifies EPUB 2/3 as the MVP input. The user's broader idea also mentions text and HTML. Do not implement three independent translators.

Use one internal document/paragraph representation and add input adapters in this order:

1. **EPUB 2/3** - first-class MVP.
2. **TXT** - later, split on blank lines and wrap the content into a minimal EPUB for export.
3. **HTML** - later, import a single HTML document, extract readable blocks and wrap them into a minimal EPUB.

TXT and HTML should reuse the same paragraph translator and EPUB exporter. Do not let these adapters delay the first EPUB-to-EPUB workflow.

---

## 2. What the repository inspection says now

Repository inspected: `https://github.com/intellibits28/SkimLingo`, `main`, as visible on 2026-12-11.

- The latest visible **SkimLingo M1 debug APK** GitHub Actions run (#3, commit `f654eb1`) completed successfully.
- The workflow runs `:app:assembleDebug` with `-PvoxnexusMt.model=` and uploads `skimlingo-m1-debug-apk`. This is a build artifact, not proof of a real-phone import/translation test.
- The artifact ZIP is reported as **18,500,900 bytes**. This is the ZIP archive size, not the exact APK file size.
- `AndroidManifest.xml` currently declares neither microphone nor network permission. The inspected main UI and native CMake file also show no active speech path.
- The repository tree still contains apparently unused ASR/speech residue: `voxnexus_asr_jni.c`, `AsrModelStore.kt`, the `speech/` package and microphone/speech resources or strings. Confirm references before deleting; do not blindly remove files that might still be required by a build.
- `README.md` still describes the upstream VoxNexus speech-enabled demo, so it is stale for SkimLingo.
- `settings.gradle.kts` still names the root project `voxnexus-mt-android`; cosmetic, not a functional blocker.
- Kotlin source namespace remains `ai.voxnexus.mt.demo` while the application ID is `ai.skimlingo.app`. This can work; do not rename packages as a cosmetic cleanup during EPUB work.

**M1 status:** a CI debug APK has been built. Do not label M1 fully accepted until the APK is installed on the Xiaomi, the imported model translates successfully, the actual APK is checked for model/microphone permission, and unused ASR residue is either removed safely or documented as intentionally excluded from the build.

---

## 3. Architecture: a small pipeline, not a new platform

Keep the existing engine bridge and add only the components required for file translation.

```text
Storage Access Framework (pick source EPUB)
                 |
                 v
          SourceBookImporter
       copy to app-private workspace
       validate ZIP / reject DRM
                 |
                 v
             EpubReader
   container.xml -> OPF -> manifest/spine
       nav/NCX -> chapter order + labels
                 |
                 v
         XhtmlBlockExtractor
     headings + paragraphs + list items
      preserve inline markup as tokens
                 |
                 v
         ParagraphTranslator
     existing VoxNexus Translator/engine
     one paragraph per request where possible
                 |
                 v
          TranslationJob
   chapter selection, progress, checkpoint
                 |
                 v
           EpubExporter
   replace selected XHTML content only
   preserve other archive resources
                 |
                 v
       Storage Access Framework
       save a NEW translated .epub
```

Suggested package boundaries:

- `epub/`: ZIP validation, OPF/container parsing, spine/TOC reading, XHTML writing and EPUB export.
- `segment/`: block extraction, inline-token protection and paragraph sizing.
- `translation/`: a thin adapter around the existing engine translator. Do not fork or rewrite the JNI engine.
- `job/`: sequential job state, progress, cancellation and checkpointing.
- `ui/`: import, book summary, chapter selection, target language, progress and export.

Do not create a generic plugin framework, arbitrary document conversion framework, reader UI or model-router abstraction.

---

## 4. Milestones and acceptance gates

### M1 - Android fork and one-text translation

**Current stage.** Finish verification; do not add EPUB code in this milestone.

Acceptance:
- App installs as SkimLingo on the arm64 phone.
- Model is imported through SAF; APK contains no `.gguf` and the model is not committed.
- English -> Myanmar and a supported non-English -> English test both work on-device.
- No microphone permission or speech UI.
- About retains required license notices and "Powered by VoxNexus".
- Record exact APK byte size, SHA-256, build run/commit, install result and verbatim test outputs.

### M1.1 - cleanup and handoff (small, bounded)

- Search all source/build/resource references to ASR and remove only genuinely dead ASR code, native source, dependencies, resources and strings.
- Confirm the JNI engine bridge and translation build still work.
- Update README, app display text and build instructions to describe SkimLingo accurately.
- Add CI checks that fail if microphone permission or a `.gguf` asset enters the APK.
- Do not change the engine, language coverage or visual design unless a test exposes a blocker.

### M2 - EPUB read-only inspection + lossless no-op roundtrip

No translation yet.

1. Pick an EPUB with Android's Storage Access Framework.
2. Copy it into app-private storage. Never modify the selected original.
3. Validate it as a ZIP and locate `META-INF/container.xml`, OPF, manifest and spine.
4. Read EPUB 3 `nav.xhtml` or EPUB 2 NCX for chapter labels.
5. Show title, author, language and chapter list.
6. Export a no-op copy: same entries and bytes wherever possible; if ZIP recompression changes archive bytes, compare the uncompressed entry contents and metadata instead.
7. Open the exported file in at least one external reader.

Acceptance:
- EPUB 2 and EPUB 3 samples open.
- Chapter order follows the OPF spine, not alphabetical filename order.
- Images, CSS, fonts, nav/NCX and unrelated resources survive.
- The original source file's SHA-256 is unchanged.
- DRM/encryption is detected and rejected clearly; no attempt to remove it.
- Corrupt ZIP, missing container/OPF and unsupported fixed-layout cases fail safely.

### M3 - XHTML block extraction and one-chapter translation proof

- Parse XHTML as XML/HTML with a tested parser; do not use regex to rewrite markup.
- Extract only readable blocks: `h1-h6`, `p`, `li`, `blockquote`, `figcaption`, `dt`, `dd`, and optionally simple table cells.
- Ignore `script`, `style`, empty blocks and page-number-only blocks.
- Preserve block order and stable IDs. Keep all untouched elements/resources.
- Translate one selected chapter only.
- Normalize layout whitespace inside a paragraph so accidental source line wrapping does not turn one paragraph into multiple engine requests.
- Preserve inline tags with collision-resistant placeholders such as `XEM1X`, `XA1X`, `XSTRONG1X`. Verify every expected token occurs exactly once before restoring markup. If token integrity fails, do not silently produce broken XHTML: retry once without inline preservation or keep that block original and report it.
- Do not send raw XHTML, HTML tags or CSS to the model.

Acceptance:
- One chapter's paragraphs are translated in source order.
- Inline emphasis/link/sup/sub markup is restored correctly in test fixtures.
- A failed paragraph does not corrupt the chapter or lose the source text.
- A chapter with no eligible text remains unchanged.

### M4 - translation job and recoverable progress

The model is local but a whole book may take a long time. Use a sequential job, not parallel inference.

Minimum job state:
- book identity and source-file hash
- source/target language
- selected chapters
- per-block stable ID and source hash
- translated text and status (`pending`, `done`, `failed`, `edited` only if editing is later added)
- current chapter/block, timestamps and error summary

Rules:
- One engine request at a time; keep the engine's existing threading strategy.
- Save a completed block/checkpoint before advancing.
- Resume by skipping blocks whose source hash and language pair still match.
- Cancel safely; do not delete completed work.
- Show chapter progress and total progress. Estimated time is optional and must be labelled approximate.
- Warn the user to keep the phone charged; do not invent thermal thresholds.
- Test process death and app relaunch before claiming resume works.

Implementation choice:
- Use Room only if it materially simplifies durable per-block checkpoints and queries. Otherwise a small SQLite store is sufficient. Do not add a database solely to match a design diagram.
- Choose the Android background execution mechanism after checking the current target SDK's foreground-service restrictions. Do not assume an unlimited background service. Keep the first implementation user-visible and resumable.

Acceptance:
- A chapter can be paused/cancelled and resumed without retranslating completed blocks.
- Force-stop/relaunch recovery is tested.
- No two model inference calls run concurrently.

### M5 - EPUB export (first end-to-end usable release)

Output modes:
- **Bilingual (default):** original block followed by translated block.
- **Translation only:** replace eligible text blocks with the translation.

Export rules:
- Start from a copy of the original EPUB entries; replace only XHTML files that were translated.
- Keep `mimetype` as the first ZIP entry and store it uncompressed.
- Keep relative paths valid; do not rename content files unnecessarily.
- Update `dc:language` to the target language tag (`my` for Myanmar, `en` for English) and update the title suffix.
- Update nav/NCX labels only when their corresponding headings were translated; preserve navigation targets and IDs.
- Keep images, CSS, fonts, links and footnote targets intact.
- Write to a temporary output, validate the completed ZIP/OPF/XHTML, then rename or publish the finished file. Never expose a half-written final EPUB.
- Save through SAF to a user-selected destination. Never overwrite the source.
- For Myanmar output, test external readers for font rendering. Add an embedded Noto Sans Myanmar font only if the reader/device tests show that fallback fonts are insufficient; include the font's license if embedding it.

Acceptance:
- Exported EPUB opens in at least two external readers if available.
- Chapter navigation, images, links and footnotes still work in the supported sample set.
- Bilingual and translation-only modes both work.
- Output is not exported as "successful" if validation fails.

### M6 - practical quality and robustness (only after M5)

Keep only inexpensive checks:
- empty output
- output marked truncated by the engine
- placeholder mismatch
- suspiciously short output
- repeated identical output across different source blocks (warning only)
- source/target language mismatch or unsupported pair

Do not build a full QA dashboard in this milestone. Show a concise warning count and let the user inspect the affected chapter/block if necessary.

Deferred beyond first usable release:
- glossary UI and name extraction
- automated Burmese register detector
- manual translation editor
- translation memory shared across books
- batch import, library management and advanced EPUB repair

---

## 5. Translation rules that must not be lost

These are based on the completed Phase 0 tests and must remain regression tests:

1. Translate paragraph-by-paragraph. Do not split normal paragraphs into sentences just to simplify implementation; sentence splitting changed Burmese register in the Phase 0 test.
2. Only split an overlong paragraph when the engine rejects it or the output is truncated. Prefer conservative size limits and sentence boundaries; retry with smaller pieces only as a fallback.
3. The engine limit is up to 512 input and 512 output tokens. Keep a safety margin because Burmese output may expand.
4. The engine is plain-text and does not carry useful conversation context between requests. Do not pretend it has chapter-level memory.
5. `XEM1X`-style tokens survived Phase 0. The bracket token form did not. Use ASCII tokens of the form `X<TYPE><N>X`, verify them, and post-restore.
6. Pre-inserting Burmese glossary text is not reliable. Glossary remains deferred; if later added, use placeholders and deterministic post-replacement.
7. Numbers, URL and email preservation need regression tests. The model may render numbers with Myanmar digits, so numeric comparisons must normalize equivalent digit forms.
8. The model's translation is a readable draft, not guaranteed literary editing. Do not silently claim semantic completeness or perfect name consistency.

Regression fixture set: reuse the Phase 0 test sentences, especially the paragraph-level register test, placeholder cases, dates/numbers, URL/email, and Japanese/Chinese -> English examples.

---

## 6. EPUB safety and data-integrity rules

- Treat imported EPUB files as untrusted input.
- Reject path traversal entries (`../`, absolute paths), duplicate normalized paths, unreasonable entry counts/sizes and malformed XML.
- Never extract arbitrary ZIP entries directly to shared storage. Resolve paths within the private workspace.
- Disable external entity resolution when parsing XML (XXE protection).
- Do not execute scripts or load remote resources.
- Do not remove DRM or attempt to decrypt encrypted content.
- Keep source and output separate. Verify the source hash before and after processing.
- Use temporary files and atomic replacement for checkpoints and exports.
- Do not log book text, personal notes or full translations.
- Avoid broad storage permissions; use SAF document pickers.

---

## 7. Codex working agreement

Use one milestone per Codex task. Each task must:

1. Read this plan and the relevant source files first.
2. State the intended files to change and the tests before editing.
3. Stay inside the named milestone; list out-of-scope findings separately.
4. Preserve the JNI bridge and current model import unless the milestone explicitly requires otherwise.
5. Never commit, push, reset, discard, force-push or change branches without explicit user approval.
6. Never bundle, download in CI, or commit the GGUF model.
7. Run the narrow tests first, then the relevant Gradle build/tests.
8. Report exact commands, results, changed files and known limitations.
9. Stop and ask if an EPUB parser assumption, source format or engine behavior is uncertain; do not invent a fallback that can damage the source.

### Paste-ready Codex prompt - M2

```text
Implement SkimLingo M2 only: read-only EPUB inspection and no-op roundtrip.

First read the SkimLingo revised implementation plan. Inspect the existing repository and report the current branch/commit and working-tree status. Do not modify files until you have listed the proposed files and tests.

Scope:
- Use Android Storage Access Framework to select an EPUB.
- Copy it into app-private storage; never modify the original.
- Validate ZIP structure and safely parse META-INF/container.xml, the OPF manifest/spine, and EPUB 3 nav.xhtml or EPUB 2 NCX.
- Show book title, author, language and chapter list.
- Export a no-op copy that preserves every unmodified entry and opens in an external EPUB reader.
- Support ordinary text-first EPUB 2 and EPUB 3 only.
- Reject DRM/encryption, corrupt ZIPs, path traversal, malformed XML and unsupported cases with clear errors.

Non-goals:
- No model inference or translation.
- No job service, Room, glossary, QA dashboard, reader UI, TXT/HTML import, PDF, OCR or DRM removal.
- Do not refactor the existing JNI/model/translation code.

Security:
- Treat EPUB as untrusted input.
- Reject absolute paths, ../ traversal, duplicate normalized entry paths and unreasonable archive sizes/counts.
- Disable external XML entities.
- Do not execute scripts or fetch remote resources.
- Never extract entries into shared storage.

Tests:
- EPUB 2 with NCX.
- EPUB 3 with nav.xhtml.
- EPUB with images/CSS/font/footnotes.
- Wrong ZIP, missing container.xml, missing OPF, malformed XML, encrypted/DRM-marked EPUB, traversal path.
- Assert original source SHA-256 is unchanged.
- Validate output ZIP entry contents and mimetype ordering/storage.
- State clearly whether tests ran on JVM, emulator or physical device.

Stop after M2. Do not begin translation or M3.
Do not commit, push, reset, discard or change branches without explicit approval.
```

### Paste-ready Codex prompt - M3

```text
Implement SkimLingo M3 only: XHTML block extraction and one-chapter translation proof.

Read the revised plan and inspect the M2 implementation/tests first. Report branch, commit and working-tree status. List proposed files and tests before editing.

Scope:
- Parse chapter XHTML with a real XML/HTML parser; never rewrite XHTML with regex.
- Extract supported text blocks in document order.
- Normalize accidental line wrapping inside each paragraph.
- Preserve inline markup using verified ASCII placeholders such as XEM1X, XA1X and XSTRONG1X.
- Reinsert translated text into the original XHTML structure without changing unrelated resources.
- Reuse the existing Translator/JNI engine; do not modify the engine.
- Translate one user-selected chapter only.
- If placeholders are missing/duplicated or output is empty/truncated, preserve the original block and report the failure. No silent data loss.

Non-goals:
- No whole-book jobs, background service, pause/resume, Room, glossary, advanced QA, TXT/HTML/PDF import or reader UI.
- Do not start M4/M5.

Tests:
- Paragraphs, headings, list items, blockquotes and inline em/strong/a/sup/sub.
- Placeholder survives and restores exactly.
- Multiple paragraphs preserve order and remain separate.
- Long paragraph fallback is triggered only when necessary.
- Failed translation leaves original block intact.
- Existing Phase 0 paragraph/register and URL/email/number cases remain regression tests.

Stop after one-chapter proof and report exact tests, changed files and limitations.
Do not commit, push, reset, discard or change branches without explicit approval.
```

---

## 8. First usable release definition

SkimLingo v0.1 is usable when the user can:

1. Import an ordinary EPUB from phone storage.
2. See its title and chapters.
3. Select a chapter and translate it to Myanmar or English.
4. Review progress and safely cancel/restart.
5. Export a bilingual or translation-only EPUB.
6. Open the output in an external reader.
7. Confirm the original EPUB was not changed.

Everything else is optional until this end-to-end path works reliably on the actual phone.

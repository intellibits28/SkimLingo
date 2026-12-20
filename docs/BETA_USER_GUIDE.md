# SkimLingo Beta User Guide (English)

Welcome to the **SkimLingo** offline Android beta! SkimLingo translates plain text, Markdown
(`.md`), plain text files (`.txt`), and reflowable EPUB books (`.epub`) locally on your device
with zero internet access.

> **Note for Burmese Readers:** A Burmese Unicode version of this guide (`SkimLingo_Beta_User_Guide_MY.md`)
> is distributed alongside the beta release assets (kept outside tracked Git documentation so the
> repository's strict ASCII-only CI check stays green).

---

## 1. Requirements & Privacy

- **Device:** Android 9 (`API 28`) or higher, `arm64-v8a` CPU.
- **Offline Guarantee:** The APK has no `INTERNET` permission and no `RECORD_AUDIO` permission.
  Everything runs locally on your phone after you import a GGUF model file.
- **No Built-in Model:** The APK does not bundle AI weights to keep the download small. You import
  your own `.gguf` file once.

---

## 2. Installing & Upgrading Beta APKs

1. Download the `skimlingo-m1-debug-apk` APK from GitHub Releases or GitHub Actions artifacts.
2. Install the APK on your Android device (enable "Install unknown apps" if prompted).
3. **In-Place Upgrades:** Beta CI builds use a persistent debug signing key and a monotonically
   increasing `versionCode`, so newer beta builds install cleanly over older beta builds without
   uninstalling or wiping your Room translation progress and glossary entries.

---

## 3. Downloading & Importing the GGUF Model

1. Download a compatible GGUF model (recommended default:
   `https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF`, e.g., `VoxNexus-MT-0.6B-Q4_0.gguf`)
   using your browser or computer. The in-app Home, EPUB, and About screens show a clickable link.
2. Open SkimLingo and tap **Import model**, then select the downloaded `.gguf` file via the Android
   file picker.
3. SkimLingo checks free storage (64 MiB safety margin), validates the 4-byte GGUF header, and
   computes/stores the file's SHA-256 checksum inside app-private storage (`ModelIntegrityVerifier`).
   If the file is damaged or fails checksum verification on reload, SkimLingo reports a damaged
   model error instead of crashing.

---

## 4. Text Translation (Home Screen)

1. Tap the **FROM** and **TO** language cards to pick your source language and target language
   (`Burmese` or `English`, filtered by your model's capabilities).
2. Type or paste text and tap **Translate**. Partial output streams live, and **Stop** cancels cleanly.
3. Tap **EPUB** in the top-right bar to switch to book translation.

---

## 5. Translating Reflowable EPUB, Markdown & TXT Books

### Opening & Validating a Book
1. Tap **Open Book** (or **Open EPUB / MD / TXT**) and select a DRM-free reflowable `.epub`,
   `.md`, or `.txt` file.
2. **EPUB validation:** SkimLingo validates archive safety limits (`<= 50 MiB` compressed,
   `<= 150 MiB` uncompressed, `<= 2,000` entries, `<= 10 MiB` binary / `<= 2 MiB` XML entry caps)
   and rejects DRM-encrypted or fixed-layout (`pre-paginated`) EPUBs with a clear error message.
3. **Markdown (`.md`) protection:** SkimLingo detects YAML front matter (`--- ... ---` at file
   start) and preserves it verbatim, splits chapters by top headings, protects code blocks, inline
   code, math (`$...$` / `$$...$$`), URLs/autolinks (`<https://...>`), images, and paired emphasis
   markers (`**bold**`, `__bold__`, `*italic*`, `_italic_`, `==highlight==`, `~~strike~~`) with
   fail-closed placeholders.
4. **Plain Text (`.txt`) intake & encoding:** SkimLingo tries UTF-8 first, then falls back safely to
   common legacy encodings (notifying you which encoding was used, or refusing unreadable files
   instead of producing mojibake). It detects chapter headings (`Chapter N`, `Part N`, etc.) and
   conservatively repairs hard-wrapped webpage lines while keeping dialogue and lists separate.
5. **Unsupported-Block Import Notes:** Blocks that cannot be safely translated (such as EPUB tables,
   MathML `<math>`, `<pre>` code blocks, or Markdown code/front-matter blocks) are preserved
   unchanged by design and listed per chapter under Import Notes so they are never mixed up with
   translation failures.

### Choosing Output Mode & Chapters
- **Bilingual (default):** Keeps original source paragraphs above each translated paragraph. Output
  filenames keep the source extension (`<book>_my_bilingual.epub`, `.md`, or `.txt`).
- **Translation only:** Replaces source text with translated text while preserving document
  structure (`<book>_my.epub`, `.md`, or `.txt`).
- Expand the chapter list to select specific chapters or translate the whole book.

### Long-Running Reliability, Thermal Guard & Resume
- **Foreground Service (`BookTranslationService`):** Once started, a persistent notification shows
  block progress, ETA, and **Pause**, **Resume**, and **Stop** controls. Grant notification
  permission on Android 13+ when asked so status remains visible.
- **Thermal Cooldown & Battery Advisory:** If your phone heats up (`SEVERE` or higher thermal state),
  SkimLingo automatically pauses after the active chunk, lets the device cool down, and resumes once
  safe. Plug in a charger for full-book runs when warned about low battery or long ETAs.
- **Resume & Cache (Room DB):** Progress and chunked segments are saved block-by-block. Closing or
  stopping and resuming later skips completed (`done` / `edited`) blocks automatically.
- **Script-Aware Chunking & Recovery:** Long paragraphs use a script-aware `180`-estimated-token
  budget along sentence/clause boundaries (splitting placeholder-bearing blocks only when paired
  marker nesting depth is 0). If a chunk hits input or output limits, SkimLingo halves and retries
  up to depth 3; if emphasis placeholders fail restore or trigger copy-through, it retries once with
  emphasis stripped while keeping code/links/math protected and flags formatting loss.

---

## 6. Using the Glossary (Consistent Names & Terms)

1. On the EPUB screen, tap **Manage** next to **Glossary**.
2. SkimLingo scans selected chapters for repeated capitalized names (proper-noun candidates) so you
   can tap a candidate and supply a target translation.
3. Under the hood, SkimLingo substitutes glossary matches with `XNAME<N>X` ASCII tokens before
   translation and restores your target term afterward -- avoiding prompt pollution in Burmese.
4. **Backup & Share via JSON:** Use **Export JSON** and **Import JSON** on the Glossary screen to
   save or load portable `.json` glossary files (`schemaVersion = 1`). Updating or importing glossary
   entries automatically invalidates affected cached/flagged segments so re-translation picks up
   your new terms.

---

## 7. Automated QA, Pre-Export Preflight & Validated Export

After translation, SkimLingo runs 11 deterministic QA checks (`EMPTY_OR_TOO_SHORT`,
`SOURCE_SCRIPT_BLEED`, `NUMBER_MISMATCH`, `BURMESE_REGISTER_MIX`, `PLACEHOLDER_INTEGRITY`,
`REPETITION_LOOP`, `NON_UNICODE_ZAWGYI`, `INLINE_MARKUP_DROPPED`, `GLOSSARY_TOKEN_DROPPED`,
`MARKER_REPAIRED`, `COPY_THROUGH_AFTER_RETRY`):

- **Flagged Does Not Mean Dropped:** A QA flag is a review warning, not a failure. Exported files
  **include translations for all translated, edited, and QA-flagged segments**, repair dropped
  image/note markers where safe, and keep original source text only for failed, empty, or
  preserved-by-design blocks.
- **Pre-Export Preflight Summary:** Before writing an export, SkimLingo shows unified counts for
  translated, flagged, failed, kept-original, and preserved-unsupported blocks plus any section
  formatting-loss count, and warns clearly when a draft export has unfinished segments without
  blocking export.
- **Validated Atomic Export:** Every EPUB, Markdown, and TXT export is built to a temporary target
  and validated (EPUB zip structure, `mimetype` first/uncompressed, parseable OPF/spine, UTF-8
  readback, and zero `X<TYPE><N>X` placeholder leaks) before replacing the final file; if one
  chapter fails XHTML reconstruction, SkimLingo keeps that chapter's original source text rather
  than failing the whole export.
- **Review Queue (`Review flagged / failed`):** Open the Review screen to compare source vs.
  translation, edit text directly, re-translate individual blocks, keep original, or use **Accept
  all** grouped by flag reason when a warning (such as `BURMESE_REGISTER_MIX` or `NUMBER_MISMATCH`)
  is acceptable to you.
- **Burmese Reading Support:** When translating into Burmese (`my`), SkimLingo automatically embeds
  SIL OFL `Noto Sans Myanmar` and `@font-face` CSS inside exported EPUBs so e-readers without a
  built-in Myanmar font render Burmese cleanly.

---

## 8. Known Beta Limitations

- **UI Language:** App menus are currently in English (plus existing Simplified/Traditional Chinese
  resources). Burmese UI localization (`values-my/strings.xml`) is deferred because the bundled
  display serif font (`song_serif.otf`) does not yet include Myanmar glyphs.
- **Unsupported EPUBs & Blocks:** DRM-protected EPUBs and fixed-layout (`pre-paginated`)
  comics/textbooks are rejected cleanly; tables, MathML, and preformatted blocks inside reflowable
  books are preserved untranslated by design and listed in Import Notes.
- **Legacy Cached Books:** Books cached before Stage 2 formatting tracking show formatting status
  as unknown/not tracked until re-translated; older `.txt`/`.md` imports recompute import notes when
  opened if needed.
- **Reporting Beta Issues:** Include device model, Android version, book format (`.epub`/`.md`/`.txt`)
  and chapter summary, whether the issue happened in single-text or book mode, and any QA flag or
  error message shown.

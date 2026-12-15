# SkimLingo Beta User Guide (English)

Welcome to the **SkimLingo** offline Android beta! SkimLingo translates plain text and reflowable
EPUB books locally on your device with zero internet access.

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

## 5. Translating Reflowable EPUB Books

### Opening & Validating a Book
1. Tap **Open EPUB** and select a DRM-free reflowable `.epub` file.
2. SkimLingo validates archive safety limits (`<= 50 MiB` compressed, `<= 150 MiB` uncompressed,
   `<= 2,000` entries, `<= 10 MiB` binary / `<= 2 MiB` XML entry caps) and rejects DRM-encrypted or
   fixed-layout (`pre-paginated`) EPUBs with a clear error message.

### Choosing Output Mode & Chapters
- **Bilingual (default):** Keeps original source paragraphs above each translated paragraph. Output
  filenames use `<book>_my_bilingual.epub` (or `_en_bilingual.epub`).
- **Translation only:** Replaces source text with translated text. Output filenames use
  `<book>_my.epub` (or `_en.epub`).
- Expand the chapter list to select specific chapters or translate the whole book.

### Long-Running Reliability, Thermal Guard & Resume
- **Foreground Service (`BookTranslationService`):** Once started, a persistent notification shows
  block progress, ETA, and **Pause**, **Resume**, and **Stop** controls. Grant notification
  permission on Android 13+ when asked so status remains visible.
- **Thermal Cooldown & Battery Advisory:** If your phone heats up (`SEVERE` or higher thermal state),
  SkimLingo automatically pauses after the active chunk, lets the device cool down, and resumes once
  safe. Plug in a charger for full-book runs when warned about low battery or long ETAs.
- **Resume & Cache (Room DB):** Progress and a `(sourceHash, sourceLang, targetLang, glossaryVersion)`
  cache are saved block-by-block. Closing or stopping and resuming later skips completed (`done` /
  `edited`) blocks automatically.
- **Long Paragraphs:** Plain paragraphs use a conservative `640`-character chunk budget along
  sentence boundaries; if a chunk still hits the model's output limit, SkimLingo automatically splits
  it into smaller sub-chunks (down to `80` characters) to recover without dropping text.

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

## 7. Automated QA, Review & Export Semantics

After translation, SkimLingo runs 9 deterministic QA checks (`EMPTY_OR_TOO_SHORT`,
`SOURCE_SCRIPT_BLEED`, `NUMBER_MISMATCH`, `BURMESE_REGISTER_MIX`, `PLACEHOLDER_INTEGRITY`,
`REPETITION_LOOP`, `NON_UNICODE_ZAWGYI`, `INLINE_MARKUP_DROPPED`, `GLOSSARY_TOKEN_DROPPED`):

- **Flagged Does Not Mean Dropped:** A QA flag is a review warning, not a failure. Exported EPUBs
  **include translations for all translated, edited, and QA-flagged segments**, and fall back to
  original source text **only** for failed, empty, or missing blocks.
- **Review Queue (`Review flagged / failed`):** Open the Review screen to compare source vs.
  translation, edit text directly, re-translate individual blocks, keep original, or use **Accept
  all** grouped by flag reason when a warning (such as `BURMESE_REGISTER_MIX` or `NUMBER_MISMATCH`)
  is acceptable to you.
- **Burmese Reading Support:** When translating into Burmese (`my`), SkimLingo automatically embeds
  SIL OFL `Noto Sans Myanmar` and `@font-face` CSS inside the exported EPUB so e-readers without a
  built-in Myanmar font render Burmese cleanly.

---

## 8. Known Beta Limitations

- **UI Language:** App menus are currently in English (plus existing Simplified/Traditional Chinese
  resources). Burmese UI localization (`values-my/strings.xml`) is deferred because the bundled
  display serif font (`song_serif.otf`) does not yet include Myanmar glyphs.
- **Unsupported EPUBs:** DRM-protected EPUBs and fixed-layout (`pre-paginated`) comics/textbooks
  are rejected cleanly.
- **Reporting Beta Issues:** Include device model, Android version, target book/chapter summary,
  whether the issue happened in single-text or EPUB mode, and any QA flag or error message shown.

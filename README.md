# SkimLingo

SkimLingo is a lightweight, offline Android translator for text and reflowable EPUB books powered by the on-device `VoxNexus-MT-0.6B` (`voxnexus-mt.cpp`) engine. It requests no `INTERNET` or `RECORD_AUDIO` permission and never bundles model weights in the APK.

## Features

- **Offline Text Translation:** Translates typed or pasted text line by line on a single-threaded native engine dispatcher, supporting model source languages and targeting Myanmar (`my`) or English (`en`) when supported by the loaded model.
- **Reflowable EPUB Book Translation:** Imports DRM-free reflowable `.epub` files through Android's system file picker and validates archive/XML limits cleanly (DRM and `pre-paginated` fixed-layout EPUBs are rejected).
- **Bilingual & Translation-Only Export:** Exports `<book>_<lang>_bilingual.epub` (default) or `<book>_<lang>.epub` with heading-driven TOC/OPF metadata updates and conditional SIL OFL `Noto Sans Myanmar` font embedding when `target == "my"`.
- **Long-Run Reliability & Versioned Resume Cache:** Persists book jobs, per-block progress, and `(sourceHash, sourceLang, targetLang)` translations in Room (with `CHUNKING_VERSION = 2` in the cache hash so chunk-budget changes retranslate old AI segments without overwriting user edits). Includes a `dataSync` Foreground Service (`Pause` / `Resume` / `Stop` notifications), thermal cooldown auto-pause, battery advisory, rolling ETA, and a `640`-character plain-block chunk budget with bounded adaptive sub-chunk recovery.
- **Placeholder Glossary (`XNAME<N>X`):** Scans chapters for proper-noun candidates, protects glossary terms as ASCII placeholders during inference and restores target terms afterward, supports per-pair cache invalidation, and imports/exports portable JSON glossaries via SAF.
- **Automated QA & Review UI:** Flags suspect segments across 9 deterministic checks, preserves translated and QA-flagged blocks on export (falling back to source text only for failed, empty, or missing segments), and provides edit, re-translate, keep-original, and bulk-accept actions grouped by flag reason.

## Documentation

- [Beta User Guide (English)](docs/BETA_USER_GUIDE.md) -- installation, model import, EPUB workflow, glossary, and QA review (the Burmese Unicode guide `SkimLingo_Beta_User_Guide_MY.md` is attached on GitHub Releases to keep tracked docs ASCII-only).
- [Architecture Overview](docs/architecture.md) -- module boundaries, Room schema, chunking pipeline, and CI checks.
- [M1-M6 Scope Summary](SKIMLINGO.md) and [Changelog](CHANGELOG.md).

## Known Limitations

- App UI strings are currently in English (plus existing Chinese resources); Burmese UI localization (`values-my/`) is not implemented yet.
- Translation quality reflects block/chunk-level inference from the on-device 0.6B model rather than chapter-wide semantic coherence.

## Requirements & Model Import

- **Device:** Android 9 (`API 28`) or later on `arm64-v8a`, with storage for your imported model and private app copy (`64 MiB` free-space margin).
- **Model:** Obtain a compatible `.gguf` model from [VoxNexus-MT-0.6B-GGUF](https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF) after reading its access-controlled license.
- **Import & Integrity:** Select the `.gguf` file via Android's file picker inside the app. SkimLingo validates the GGUF header and records/verifies a SHA-256 checksum on private storage (replacing the previous imported copy atomically).
- **Licenses & Compliance:** Model use is governed by the [VoxNexus MT Community License 1.0](https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF/blob/main/LICENSE) and the [Gemma Terms of Use](https://gemma.ai/resources/terms/).

## Builds, Signing & Verification

- **GitHub Actions CI & Persistent Beta Signing:** Release and debug APKs are built by `.github/workflows/ci.yml` and `.github/workflows/skimlingo-m1-apk.yml` without bundled models (`-PvoxnexusMt.model=`). Beta debug APKs use a persistent debug keystore and monotonic CI `versionCode` so consecutive beta builds upgrade in place without losing Room progress or glossary data.
- **Permissions:** Manifest omits `INTERNET` and `RECORD_AUDIO`, requesting only `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, and `POST_NOTIFICATIONS` for active book translation runs.
- **Local Termux Checks (JDK 17):** Run `./gradlew --no-daemon :app:lintDebug :app:testDebugUnitTest --tests '*Epub*Test*' --tests '*Glossary*Test*'`. Some Robolectric screen tests require Linux x86_64 native libraries and are verified in GitHub Actions (`applicationId = "ai.skimlingo.app"`).

## Attribution and Licenses

SkimLingo is forked from `VoxNexusAI/voxnexus-mt-android` and released with the `voxnexus-mt.cpp` engine under the MIT License, with third-party notices in [NOTICE](NOTICE) and **Open-source licenses** inside the app. Commercial or derivative distributions of the model must retain **Powered by VoxNexus** attribution and comply with the model license and Gemma terms.

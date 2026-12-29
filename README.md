# SkimLingo

SkimLingo is an Android translator for single-text and full-document workflows (`.epub`, `.md`, and `.txt`). It supports fully offline on-device translation via `VoxNexus-MT-0.6B` (`voxnexus-mt.cpp`) as well as an optional Cloud Mode using your own configured API keys stored in Android Keystore. Model weights (`.gguf`) are never bundled inside the APK.

## Features

- **Local Offline & Optional Cloud Mode:** Local Mode translates typed or imported content completely on-device via `voxnexus-mt.cpp` with no network traffic. Cloud Mode supports `GEMINI`, `OPENAI`, `OPENROUTER`, and `CUSTOM` endpoints with runtime-only `SecretKeyStore` key access, explicit consent, persisted connection `Last ping`, sanitized reasoning output, and instant Local fallback.
- **EPUB, Markdown & Plain-Text Book Pipeline:** Imports DRM-free reflowable `.epub`, `.md`, and `.txt` files through Android's document picker with encoding fallback checks, conservative webpage hard-wrap repair, YAML front matter preservation, Markdown emphasis/autolink/code/math placeholders, unsupported-block Import Notes, and validated atomic export (`<book>_<lang>_bilingual.*` or `<book>_<lang>.*`).
- **Chunking, Glossary, QA & Resume Cache:** Uses Room persistence (`CHUNKING_VERSION = 3`, `PROCESSING_VERSION = 2`) with a `180`-token script-aware chunk budget, bounded depth-3 halving retry, emphasis fallback retry, marker repair, `XNAME<N>X` glossaries with SAF JSON import/export, Pre-export Preflight Summary, and Cloud/Local segment `Re-translate` inside `Review segments`.
- **Bundled & Custom Cloud Skills (`P-05a`):** Includes opt-in bundled Cloud book skills and guarded user-imported `.md`/`.txt` custom skills (`custom-<slug>`, stored in `noBackupFilesDir`, explicit per-selection confirmation dialog).
- **Burmese UI Localization:** Supports system `values-my` Burmese localization alongside English and defaults fresh installs to `English -> Myanmar` (`en -> my`).

## Documentation

- [Beta User Guide (English)](docs/BETA_USER_GUIDE.md) -- installation, model import, book workflow, glossary, and QA review (Burmese Unicode guide `SkimLingo_Beta_User_Guide_MY.md` is attached on GitHub Releases to keep tracked docs ASCII-only).
- [Architecture Overview](docs/architecture.md) -- module boundaries, Room schema, chunking pipeline, and CI checks.
- [Status](STATUS.md), [Handoff](HANDOFF.md), [Debt & Deferred](docs/DEBT_AND_DEFERRED.md), and [Changelog](CHANGELOG.md).

## Requirements & Model Import

- **Device:** Android 9 (`minSdk = 28`) or later (`targetSdk = 36`), `arm64-v8a` CPU, and sufficient storage for an imported `.gguf` model plus `64 MiB` free-space margin when using Local Mode.
- **Model:** Obtain a compatible `.gguf` model from [VoxNexus-MT-0.6B-GGUF](https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF) after accepting its license.
- **Import, Integrity & Removal:** Import `.gguf` models via Android's file picker (`ModelIntegrityVerifier` verifies GGUF magic and SHA-256 checksums on `noBackupFilesDir`). You can remove imported weights anytime from About using the explicit `Delete imported model?` dialog without force-closing.
- **Licenses & Compliance:** Model use is governed by the [VoxNexus MT Community License 1.0](https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF/blob/main/LICENSE) and the [Gemma Terms of Use](https://gemma.ai/resources/terms/).

## Builds, Signing & Verification

- **CI & Unsigned Checks (`.github/workflows/ci.yml`):** Builds debug and unsigned R8 release APKs (`-PvoxnexusMt.model=`), runs lint and JVM/Robolectric tests, validates CycloneDX SBOM (`tools/release/sbom.py`), checks `16 KB` `.so` alignment, and enforces `ai.skimlingo.app` permission allowlists (`INTERNET`, FGS dataSync, notifications; `RECORD_AUDIO` blocked).
- **Beta Debug APKs (`.github/workflows/skimlingo-m1-apk.yml`):** Signs `main` debug APKs with the persistent `DEBUG_KEYSTORE_*` (`CN=SkimLingo Debug`) and monotonic `GITHUB_RUN_NUMBER` `versionCode` for in-place beta upgrades across debug prereleases.
- **Signed Release Workflow (`.github/workflows/release.yml` & `tools/release/make_release.py`):** Requires `VNMT_KEYSTORE_*` secrets (or local `keystore.properties`) and checks out full tag history (`fetch-depth: 0`). Outputs `SkimLingo-<tag>-arm64-v8a-release.apk`, `SkimLingo-<tag>.cdx.json`, `SkimLingo-<tag>-symbols.zip` (native libs + R8 `mapping.txt`), `SHA256SUMS.txt`, and `release-notes.md`. Verify downloads with `sha256sum -c SHA256SUMS.txt` and `apksigner verify --print-certs <apk>`.
- **Important Upgrade / Uninstall Warning:** Because `android:allowBackup="false"`, moving between the persistent-debug beta key (`CN=SkimLingo Debug`) and a dedicated release signing key requires uninstalling the previous APK first, which wipes Room databases, preferences, Cloud keys/profiles, custom skills, and app-private `.gguf` copies.
- **Local Termux Checks (JDK 17):** Run `./gradlew --no-daemon :app:lintDebug :app:testDebugUnitTest --tests '*Epub*Test*' --tests '*Glossary*Test*'` and `python3 -m unittest tools/release/test_make_release.py`. Never run APK/CMake assembly in Termux; Robolectric and full release verification run in GitHub Actions (`applicationId = "ai.skimlingo.app"`).

## Attribution and Licenses

SkimLingo is forked from `VoxNexusAI/voxnexus-mt-android` and released with the `voxnexus-mt.cpp` engine under the MIT License, with third-party notices in [NOTICE](NOTICE) and **Open-source licenses** inside the app. Commercial or derivative distributions of the model must retain **Powered by VoxNexus** attribution and comply with the model license and Gemma terms.

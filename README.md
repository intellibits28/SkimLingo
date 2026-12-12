# SkimLingo

SkimLingo is a lightweight, offline Android app for translating typed or pasted text with the VoxNexus MT model. Inference runs on the phone through the existing `voxnexus-mt.cpp` engine. The app does not request network or microphone access.

This M1/M1.1 build translates text only. EPUB import, reading, translation and export are not implemented. Source-language choices come from the imported model. Target choices are restricted to Myanmar (`my`) and English (`en`), when supported by that model. A model's language list does not guarantee translation quality for every text. Each nonblank input line is translated independently. Only a line rejected as too long is split into sentences; if needed, an overlong sentence is split into smaller pieces. Splitting can reduce context between pieces.

## Requirements

- An arm64 Android phone running Android 9 (API 28) or later.
- A compatible VoxNexus MT GGUF model, obtained by the user from the [VoxNexus-MT-0.6B-GGUF model page](https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF). The repository is access-controlled; read and accept its license before downloading.
- Storage for the model and the app's private copy.

## Model import and troubleshooting

The app does not download models. The user selects a GGUF file with Android's system file picker. The app checks its GGUF header and copies it into private, non-backed-up app storage. The original file is not modified. Import is available from the initial no-model screen and from About. To replace the imported model, choose Import model in About; this replaces the private imported copy. A valid GGUF header does not guarantee that the engine supports the model.

### Troubleshooting

- **Not a GGUF model:** choose the model file itself; import checks the GGUF header.
- **Incomplete or damaged model:** if Android reports the source size, the app checks that the copied byte count matches it. Select the file again or obtain a fresh copy.
- **Not enough storage:** for a known-size file, import requires the model size plus a 64 MiB free-space margin.
- **Could not read the model:** retry with a readable file selected through Android's system picker.
- **Unsupported model or load failure:** the header check does not establish engine compatibility. Use a model supported by the VoxNexus MT engine.

If a replacement fails while the file is being imported, the currently loaded model can remain active. Once loading the replacement begins, the old native model is closed to free memory; if the new model then fails to load, the app reports a model-load failure and the old model is not guaranteed to remain available.

The model is governed by the [VoxNexus MT Community License 1.0](https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF/blob/main/LICENSE) and the [Gemma Terms of Use](https://gemma.ai/resources/terms/). Commercial use and redistribution have additional terms; read the model license and NOTICE before use.

## APK builds and validation

Build APKs through GitHub Actions. Do not run APK assembly or Android SDK CMake tasks in Termux.

The [`SkimLingo M1 debug APK` workflow](.github/workflows/skimlingo-m1-apk.yml) builds and uploads a no-model debug APK. The [`CI` workflow](.github/workflows/ci.yml) also builds debug and release variants and checks licenses, APK identity and permissions, bundled model files, and native library alignment. Both workflows inspect the APKs they build and upload artifacts. An artifact is build evidence, not proof of installation or translation quality.

## Termux checks

```sh
./gradlew --no-daemon :app:testDebugUnitTest
./gradlew --no-daemon :app:lintDebug
./gradlew --no-daemon :app:releaseDependencies -PvoxnexusMt.model=
python -m py_compile tools/release/sbom.py tools/release/make_release.py tools/cloud/run_device.py
git diff --check
```

Some Robolectric tests may fail in Termux because of host native-library incompatibilities. Treat those failures as an environment limitation and rerun the test task in GitHub Actions, the authoritative APK-build and CI environment. After a successful Actions run, download that exact debug APK artifact, install it on an arm64 phone, import the model through the system picker, and test English to Myanmar plus a supported non-English to English pair. The application ID is `ai.skimlingo.app`.

The translation engine and JNI bridge are built from the existing source tree. The app uses Android's system picker for model import; it does not request broad storage access. Input text and translation are held in app state for the active session; imported models are stored privately on the device.

## Attribution and licenses

The app and the `voxnexus-mt.cpp` engine are distributed under the MIT License, with third-party notices in [NOTICE](NOTICE) and the app's Open-source licenses page. The model has its own license and terms. Products using the model commercially must retain the required **Powered by VoxNexus** attribution.

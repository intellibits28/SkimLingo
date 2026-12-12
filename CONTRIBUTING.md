# Contributing

## What this repository is

SkimLingo is an offline Android text translator built on [voxnexus-mt.cpp](https://github.com/VoxNexusAI/voxnexus-mt.cpp), the
on-device inference engine used by the VoxNexus translation model. The app is Kotlin and Jetpack Compose with a small
JNI bridge; the engine is a git submodule in `third_party/voxnexus-mt.cpp` and is built from source by Gradle.
[docs/architecture.md](docs/architecture.md) explains how the pieces fit together.

## Which changes are welcome

- fixes for crashes, wrong behavior and layout problems on real phones
- accessibility, translations of the user interface, and support for more screen sizes
- performance and memory work in the app and in the JNI bridge
- tests (JVM unit tests run without a phone, see below) and documentation

Changes to the engine itself (the library, model support, conversion, speed of inference) belong in
voxnexus-mt.cpp; this repository only moves the submodule to a new engine commit.

For a large change or a new feature, open an issue first.

## AI-assisted contributions

AI-assisted contributions are allowed, with two conditions:

- Disclose in the pull request how AI was used (the pull request template has a field for this). Trivial
  autocomplete needs no disclosure.
- You must understand every line you submit and be able to explain it to a reviewer without AI help. You are
  responsible for the change, however it was produced.

## Coding style

- Kotlin: the official Kotlin style (`kotlin.code.style=official`), 4 spaces, no wildcard imports. Keep logic that
  can be tested without Android out of composables (see `ui/LanguagePair.kt`, `ui/Stats.kt`, `engine/Translator.kt`).
- C++ (JNI): the style of voxnexus-mt.cpp / llama.cpp: 4 spaces, `snake_case`, `void * ptr`, short comments.
- Python (`tools/`): must pass `flake8` with the repository's `.flake8`.
- ASCII only in code and docs (`-` not an em-dash, `->` not an arrow). Exceptions: translated strings in
  `app/src/main/res/values-*/` and the test sentences in `tools/cloud/cases.tsv`. Write other characters in the
  English strings as `\uXXXX`.
- Colors, sizes and type come from `ui/theme/VoxTheme.kt`; do not add Material colors or literal sizes to screens.
- Every user-visible string goes into `strings.xml`, with its Chinese versions in `values-zh/strings.xml`
  (Simplified) and `values-b+zh+Hant/strings.xml` (Traditional). A new UI language also goes into
  `res/xml/locales_config.xml`.

### Strings, the title font and the logo

Titles use `res/font/song_serif.otf`, a subset of Noto Serif CJK that only contains the characters of the UI
strings. After adding or changing strings, regenerate it (CI fails otherwise). The same script draws the logo and
the launcher icons, whose two letters come from Noto Serif CJK Bold:

```sh
python -m venv .venv && .venv/bin/pip install -r tools/brand/requirements.txt
.venv/bin/python tools/brand/make_brand.py --res app/src/main/res \
    --serif /path/to/NotoSerifCJK-Regular.ttc#2 --bold /path/to/NotoSerifCJK-Bold.ttc#2
```

On Debian and Ubuntu both fonts are in the `fonts-noto-cjk` package
(`/usr/share/fonts/opentype/noto/NotoSerifCJK-Regular.ttc` and `NotoSerifCJK-Bold.ttc`; index 2 is the SC face).

## Tests to run before a pull request

Run supported local checks in Termux:

```sh
./gradlew --no-daemon :app:testDebugUnitTest
./gradlew --no-daemon :app:lintDebug
./gradlew --no-daemon :app:releaseDependencies -PvoxnexusMt.model=
python -m py_compile tools/release/sbom.py tools/release/make_release.py tools/cloud/run_device.py
git diff --check
```

Do not run `assembleDebug`, `assembleRelease`, or Android SDK CMake tasks in Termux. Robolectric tests that fail due to
Termux host native-library incompatibility must be rerun in GitHub Actions; this is an environment limitation unless
the compatible Actions run also fails. Actions is authoritative for APK builds, JVM/UI tests, lint, APK permissions,
GGUF exclusion, and native packaging checks. The dedicated M1 workflow uploads a debug APK with no bundled GGUF and
does not run device validation. For manual phone testing, download that artifact, install it on an arm64 phone, import
a compatible GGUF through the app's import UI and Android system document picker, wait for the model-ready state, and
then perform the required translation checks manually. A GGUF header alone does not establish engine compatibility.

`tools/cloud/run_device.py` is an automated case runner, not an interactive import flow. Its normal `--apk` path waits
for `VNMT_READY` before running `tools/cloud/cases.tsv`; it does not pause for a user to import a model. Do not present
it as the direct automated path for a fresh no-model M1 installation. It can still install a supplied APK and save
results and screenshots when the model-ready requirement is already met. Attach screenshots of UI changes to the pull
request.

The app only runs on arm64 phones (`arm64-v8a`); the usual x86_64 emulator images cannot load the engine.

## Releases

Maintainers release from main:

1. Give the top section of CHANGELOG.md its version and date (`## X.Y.Z - YYYY-MM-DD`) and commit it.
2. Tag the commit `vX.Y.Z` (`git tag -a`). The app version is derived from the tag (see the README), so there is no
   version number to edit.
3. CI builds and validates an unsigned release APK. The current Actions workflows do not sign or publish releases.
   Do not run local APK assembly in Termux.

Release APKs never bundle a model. The signing key stays outside the repository and must be backed up: every update
has to be signed with the same key.

A new dependency with a license other than Apache-2.0, or a new native library, font or asset, fails the license
check until its notice is bundled (`licenses/`, NOTICE, the Open-source licenses page) and `tools/release/sbom.py`
lists it.

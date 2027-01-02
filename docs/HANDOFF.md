# Developer & Agent Handoff Guide

- **Canonical handoff file.** Root [HANDOFF.md](../HANDOFF.md) points here.
- **Project status:** **Resting after `v0.2.0-beta.4`** apart from owner-initiated fix `PR #43` (`main` @ `c69a0901d07d06dba3484846e51dd8b6406dbb77`; latest published prerelease `v0.2.0-beta.4` remains at `85bde6b6`, `2026-12-30` -- no new release was made for `PR #43`, so the published `v0.2.0-beta.4` APK does not contain the `PR #43` fix).
- For current backlog and evidence hashes, read [docs/STATUS.md](STATUS.md), [docs/DEFERRED.md](DEFERRED.md), and [docs/DECISIONS.md](DECISIONS.md).

---

## 1. Local Environment & Build / Verification Commands

### Standard JVM / Lint / Python Tooling Checks
Run from repository root:
```bash
./gradlew :app:testDebugUnitTest :app:lintDebug
python3 -m unittest -v tools/release/test_make_release.py
flake8 tools/
python3 tools/brand/make_brand.py --res app/src/main/res --check
```

### Pure 7-Bit ASCII Repository Gate (matches `.github/workflows/ci.yml`)
CI rejects non-ASCII bytes in all tracked files except `^app/src/main/res/values-[^/]+/strings\.xml$`, `^tools/cloud/cases\.tsv$`, `^gradlew$`, `\.(png|otf|jar)$`, and `\.my\.md$` (Myanmar documentation):
```bash
python3 -c '
import os, re, subprocess, sys
skip = re.compile(r"^(app/src/main/res/values-[^/]+/strings\.xml|tools/cloud/cases\.tsv|gradlew)$|\.(png|otf|jar)$|\.my\.md$")
bad = []
for p in subprocess.check_output(["git", "ls-files"], text=True).splitlines():
    if not os.path.isfile(p) or skip.search(p):
        continue
    b = open(p, "rb").read()
    if any(x > 0x7F for x in b):
        bad.append(p)
if bad:
    sys.exit("NON_ASCII: " + ", ".join(bad))
print("ASCII_OK")
'
```
- **Note:** Only `*.my.md` Myanmar documentation files (such as `README.my.md` and `docs/USER_GUIDE.my.md`) are exempt from the ASCII check among Markdown docs; all English documentation and code must remain pure 7-bit ASCII.

### Termux / Android-on-Device Environment Notes
- On Termux (`android` ARM64), Gradle resource linking / Robolectric AAPT2 may fail without an ARM64 `aapt2` override (`-Pandroid.aapt2FromMavenOverride=...`). GitHub Actions `CI` (`ubuntu-latest`) runs the full JVM, Robolectric, lint, `make_brand.py --check`, and `flake8` suite cleanly.
- If `skia-pathops` (`pathops`) is unavailable locally in Termux Python when running `tools/brand/make_brand.py --check`, `fontTools` (`4.63.0`) can still verify `make_brand.check_font(Path("app/src/main/res"))` in-process, and GitHub Actions runs full `make_brand.py --res app/src/main/res --check`.
- Never commit accidental untracked local artifacts (`app/\001...`, `tools/stage1a-jvm-tests/`, stale root `.apk` files). Always stage explicit file paths (`git add -- <path>`).

---

## 2. Strict Zero-Change Locks

Unless a task prompt explicitly unlocks a specific file below, leave ALL of these untouched and confirm via `git diff --name-only`:
- `app/src/main/AndroidManifest.xml`
- `.github/workflows/ci.yml` and `.github/workflows/skimlingo-m1-apk.yml`
- `tools/release/sbom.py`
- `app/build.gradle.kts`
- `app/src/main/java/ai/voxnexus/mt/demo/cloud/CloudTransport.kt`
- `app/src/main/java/ai/voxnexus/mt/demo/cloud/SecretKeyStore.kt`
- `app/src/main/java/ai/voxnexus/mt/demo/cloud/PromptComposer.kt` (Book `compose()`, `TEMPLATE_VERSION`, `ACCURACY_LAYER`, and Book prompt hash `97bd080ca91521ce1bdefeb68c409fe12f87656c5763c5d85a096271e1ad1fc0`; single-text `composeSingleText()` updated in PR `#43` only)
- `app/src/main/java/ai/voxnexus/mt/demo/cloud/OpenAiCompatibleAdapter.kt`
- `app/src/main/java/ai/voxnexus/mt/demo/qa/TranslationQaEvaluator.kt`
- `app/src/main/java/ai/voxnexus/mt/demo/cloud/CloudEngineIdentity.kt`
- `app/src/main/java/ai/voxnexus/mt/demo/cloud/CloudRequestIdentity.kt`
- Local GGUF engine/store pipeline (`ModelStore.kt`, `EngineRepository.kt`, `Translator.kt`) unless specifically scoped (e.g., PR `#17`)

---

## 3. Standard Change Workflow & Device Gate

1. **Read-Only Scope Freeze:** Branch from latest `main`, walk target files, define non-goals and test plan, save freeze report under `~/storage/downloads/SkimLingo/`, wait for owner approval.
2. **Implementation & Boundary 2:** Implement narrowly within frozen scope, run unit tests + lint + ASCII/font checks, push branch, open PR, report CI & CodeQL run IDs, pause for hardware verification.
3. **Hardware Device Gate (`Xiaomi Mi 11 Lite 5G NE`):** Owner verifies built APK screenshots (Local GGUF import/translate/delete, Cloud BYOK + key persistence + `Last ping`, Books `.epub`/`.md`/`.txt` skills + review badges + export, `values-my` shaping) before Boundary 4 merge.
4. **Release Workflow:** Use **SkimLingo Signed Release** (`.github/workflows/release.yml`). To smoke-test a signed APK from an untagged `main` commit, run **SkimLingo Signed Release** via `workflow_dispatch` with **"Package an untagged commit"** (`allow_untagged=true`) checked; without it, `tools/release/make_release.py` fails at `git describe --tags --exact-match` because `HEAD` has no tag. Commit CI artifacts are debug APKs only; a new signed release still needs a new `vX.Y.Z-beta.N` tag after adding its `CHANGELOG.md` section. Verify `sha256sum -c SHA256SUMS.txt` and R8 APK smoke test before publishing via `gh release create ... --notes-file release-notes.md` (attach only the 4 release assets, never duplicate `release-notes.md`).

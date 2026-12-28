# SkimLingo Repository Status

- **Repository:** `intellibits28/SkimLingo`
- **Date:** `2026-12-28`
- **Main Branch HEAD:** `c23c9f9f38711d559fd9a510e6e326a9dba15d40`
- **Release Train State:** PRs `#16`, `#17`, `#18`, `#19`, and `#20` are all `MERGED` into `main`.

---

## 1. Merged Pull Requests (`#16` - `#20`)

| PR | Branch | Head SHA | Merge Commit (`main`) | Merged At (UTC) | Status | Summary |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `#16` | `i9-settings-ux` | `5da46c5c465c36ff7bdde55b88c0d5830f2da268` | `020b2031fdff359f1c98b849514a11967ace1d89` | `2026-12-27T16:36:01Z` | `MERGED` | Ronin API key security contract, compact Cloud settings wizard, non-destructive/off-main-thread legacy migration, and Cloud `ResultCard` fix. |
| `#17` | `stage1-delete-model` | `e4f84a2fe837d927462cef5b4c06a5e4f3b15398` | `101e64941a75eb3e82eb5044eee24ab63a755122` | `2026-12-27T18:04:30Z` | `MERGED` | Explicit `Delete imported model?` confirmation dialog and live `EngineRepository` reload without force-close. |
| `#18` | `stage2-sagar-skills` | `94f2474637629ff67945a51675b4a3ac6459a30f` | `876fcdf827979fa39a68a9234b019897a83d9648` | `2026-12-28T02:36:16Z` | `MERGED` | Guarded Sagar Cloud book skills integration (8 pure-ASCII `\uXXXX`-escaped bundled assets with `cnovel-common-v1.txt` dedup, `CloudSkillCatalog`/`CloudSkillLoader`/`CloudSkillRouter`, 4-layer `sagar-style-mya-than-tint` guards, Cloud-only `EpubScreen` picker + opt-in dialog). |
| `#19` | `fix-m1-apk-internet-permission` | `2f2f825415260213f1416ff8fae447ebb8e1768b` | `0cef1e045385f86d953879b1ca1ec19f29288eff` | `2026-12-28T04:45:28Z` | `MERGED` | Workflow-only fix aligning `.github/workflows/skimlingo-m1-apk.yml` permission allowlist with `.github/workflows/ci.yml` (`RECORD_AUDIO` blocked, `INTERNET` allowed, `.gguf` check unchanged). |
| `#20` | `polish-cloud-ux` | `363b7f8265b8f2584a8695eda23617b5cc04fdcc` | `c23c9f9f38711d559fd9a510e6e326a9dba15d40` | `2026-12-28T05:20:17Z` | `MERGED` | Cloud-aware Home copy, `CloudOutputSanitizer` reasoning/`</thought>` stripping, and Local `No model` card polish after delete. |

---

## 2. Pre-Merge CI, CodeQL, and M1 Debug APK Verification

| Scope | Commit SHA | `CI` Run ID / Conclusion | `CodeQL` Run ID / Conclusion | `SkimLingo M1 debug APK` Run ID / Conclusion | Notes |
| :--- | :--- | :--- | :--- | :--- | :--- |
| PR `#16` | `5da46c5c465c36ff7bdde55b88c0d5830f2da268` | `52131580165` (`success`) | `52131576031` (`success`) | - | `ci.yml` incl. Robolectric UI, SBOM, 16 KB alignment. |
| PR `#17` | `e4f84a2fe837d927462cef5b4c06a5e4f3b15398` | `52146625318` (`success`) | `52146622940` (`success`) | - | Includes Robolectric `AboutScreenTest` & `make_brand.py --check`. |
| PR `#18` | `94f2474637629ff67945a51675b4a3ac6459a30f` | `52172082407` (`success`) | `52172076654` (`success`) | - | Includes Robolectric `BookUiScreenTest` & asset ASCII check. |
| PR `#19` | `2f2f825415260213f1416ff8fae447ebb8e1768b` | `52225271721` (`success`) | `52225269876` (`success`) | - | Workflow-only change in `.github/workflows/skimlingo-m1-apk.yml`. |
| `main` (post-PR `#19`) | `0cef1e045385f86d953879b1ca1ec19f29288eff` | `52226484354` (`success`) | `52226484092` (`success`) | `52226484432` (`success`) | Artifact `skimlingo-m1-debug-apk` ID `18022860917` (`19,832,470` bytes). |
| PR `#20` | `363b7f8265b8f2584a8695eda23617b5cc04fdcc` | `52226546205` (`success`) | `52226535485` (`success`) | `52226537890` (`success`) | Includes Robolectric `HomeScreenTest`; artifact `18023031325` (`19,836,767` bytes). |

---

## 3. Post-Merge `main` Workflow Runs (`c23c9f9f38711d559fd9a510e6e326a9dba15d40`)

Triggered automatically on merge of PR `#20` at `2026-12-28T05:20:19Z` (checked before opening this docs branch):

| Workflow | Run ID | Status | Conclusion | Head SHA |
| :--- | :--- | :--- | :--- | :--- |
| `CodeQL` | `52230745363` | `completed` | `success` | `c23c9f9f38711d559fd9a510e6e326a9dba15d40` |
| `CI` | `52230746140` | `in_progress` | `pending` | `c23c9f9f38711d559fd9a510e6e326a9dba15d40` |
| `SkimLingo M1 debug APK` | `52230746186` | `in_progress` | `pending` | `c23c9f9f38711d559fd9a510e6e326a9dba15d40` |

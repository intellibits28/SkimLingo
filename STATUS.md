# SkimLingo Repository Status

- **Repository:** `intellibits28/SkimLingo`
- **Date:** `2026-12-29`
- **Main Branch HEAD:** `ac76ed1ece2d521af2ba33623d4306d56f060a27`
- **Release Train State:** PRs `#16` through `#29` are all `MERGED` into `main`.

---

## 1. Merged Pull Requests (`#16` - `#29`)

| PR | Branch | Head SHA | Merge Commit (`main`) | Merged At (UTC) | Status | Summary |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `#16` | `i9-settings-ux` | `5da46c5c465c36ff7bdde55b88c0d5830f2da268` | `020b2031fdff359f1c98b849514a11967ace1d89` | `2026-12-27T16:36:01Z` | `MERGED` | Ronin API key security contract, compact Cloud settings wizard, non-destructive/off-main-thread legacy migration, and Cloud `ResultCard` fix. |
| `#17` | `stage1-delete-model` | `e4f84a2fe837d927462cef5b4c06a5e4f3b15398` | `101e64941a75eb3e82eb5044eee24ab63a755122` | `2026-12-27T18:04:30Z` | `MERGED` | Explicit `Delete imported model?` confirmation dialog and live `EngineRepository` reload without force-close. |
| `#18` | `stage2-sagar-skills` | `94f2474637629ff67945a51675b4a3ac6459a30f` | `876fcdf827979fa39a68a9234b019897a83d9648` | `2026-12-28T02:36:16Z` | `MERGED` | Guarded Sagar Cloud book skills integration (8 pure-ASCII `\uXXXX`-escaped bundled assets with `cnovel-common-v1.txt` dedup, `CloudSkillCatalog`/`CloudSkillLoader`/`CloudSkillRouter`, 4-layer `sagar-style-mya-than-tint` guards, Cloud-only `EpubScreen` picker + opt-in dialog). |
| `#19` | `fix-m1-apk-internet-permission` | `2f2f825415260213f1416ff8fae447ebb8e1768b` | `0cef1e045385f86d953879b1ca1ec19f29288eff` | `2026-12-28T04:45:28Z` | `MERGED` | Workflow-only fix aligning `.github/workflows/skimlingo-m1-apk.yml` permission allowlist with `.github/workflows/ci.yml` (`RECORD_AUDIO` blocked, `INTERNET` allowed, `.gguf` check unchanged). |
| `#20` | `polish-cloud-ux` | `363b7f8265b8f2584a8695eda23617b5cc04fdcc` | `c23c9f9f38711d559fd9a510e6e326a9dba15d40` | `2026-12-28T05:20:17Z` | `MERGED` | Cloud-aware Home copy, `CloudOutputSanitizer` reasoning/`</thought>` stripping, and Local `No model` card polish after delete. |
| `#21` | `docs-handoff-pr16-pr20` | `19f2491b57297b565182595427ba992bae8a407f` | `0fc3e1114a6d7aa6692e34419ebc68a9edc86acf` | `2026-12-28T05:43:44Z` | `MERGED` | Docs-only handoff sync adding `STATUS.md`, `HANDOFF.md`, and `docs/DEBT_AND_DEFERRED.md` after PRs `#16`-`#20`. |
| `#22` | `polish-ping-latency` | `4d3f1954a58d57c52847539c7504365327c38f3d` | `558dea62a0c00fffbd0e2bd07ebb7e95834d6751` | `2026-12-28T06:42:07Z` | `MERGED` | Non-secret `CloudPingStatusStore`, target-fingerprint invalidation, persisted `Last ping: %1$d ms` card display, and CloudSettings UI/unit tests. |
| `#23` | `polish-segment-retranslate` | `70d8abb338949a034e372ed0bd2f401207e33e61` | `61ecb32eedc6157793bc6b95ac442c4a45a41f4b` | `2026-12-28T08:44:42Z` | `MERGED` | Cloud mode single-segment `Re-translate` in `EpubSessionController`/`EpubReviewScreen`, CloudPause state guard, single-segment retry routing, and `CloudSegmentRetranslateTest`/`BookUiScreenTest` coverage. |
| `#24` | `docs-handoff-pr22-pr23` | `3141565f948df60174d58ce3cebfa86f3d11e2e9` | `eb599162b15efac38e10f345501e590c467a7873` | `2026-12-28T09:07:22Z` | `MERGED` | Docs-only handoff sync updating `STATUS.md`, `HANDOFF.md`, and `docs/DEBT_AND_DEFERRED.md` after PRs `#22`-`#23`. |
| `#25` | `polish-review-placeholder-display` | `e2351a375a6b4659703eb7a779cf92e9db274b89` | `7aec3c23c5cbd12711f03a9afd55e8289b20c155` | `2026-12-28T10:48:39Z` | `MERGED` | Display-only `ReviewPlaceholderDisplay` badges (`[code N]`, `[bold N]`/`[/bold N]`, etc.) in `EpubReviewScreen`, raw sentinel `Edit` field + ASCII hint (`epub_review_placeholder_edit_hint`), `ReviewPlaceholderDisplayTest`, and Robolectric `BookUiScreenTest` coverage. |
| `#26` | `docs-handoff-pr24-pr25` | `e2c4c508d1915a43a3e9cf3ab1f2b927b3546eff` | `ed41831a73a2c547ce31562dd2cba67c661b9c67` | `2026-12-28T11:13:19Z` | `MERGED` | Docs-only handoff sync updating `STATUS.md`, `HANDOFF.md`, and `docs/DEBT_AND_DEFERRED.md` after PRs `#24`-`#25`. |
| `#27` | `feat-values-my-en-my-default` | `1ca60cf077e1ccfad1bb0bee811550bb6f7098bb` | `3699af66f9d2036729cdf042e28703c1f597742f` | `2026-12-28T12:36:02Z` | `MERGED` | Added `values-my/strings.xml` (`313` strings + `2` plurals), `<locale android:name="my" />` in `locales_config.xml`, `make_brand.py` Myanmar-script exemption, `LanguagePair.DEFAULT = en -> my`, `UiLogicTest.kt`, and `ValuesMyLocalizationTest.kt`. |
| `#28` | `feat-p05a-custom-cloud-skills` | `6c2f8110cf78281ef919f208a59181029f6e395c` | `58e28a9186d28bcbf66564020f3e611d24bf0f83` | `2026-12-28T13:36:18Z` | `MERGED` | Stage P05a-A core/store/router for user-imported custom Cloud skills (`UserCloudSkillValidator`, `FileUserCloudSkillStore`/`AndroidUserCloudSkillStore` in `noBackupFilesDir`, `CloudSkillCatalog` reserved-ID protection, `CloudSkillRouter` `custom-` routing, `CloudBookDispatchFactory` wiring, `UserCloudSkillStoreAndRouterTest`). |
| `#29` | `feat-p05a-b-custom-skill-ui` | `1141d1286591a6d49e59d0a4afa399267121149f` | `ac76ed1ece2d521af2ba33623d4306d56f060a27` | `2026-12-28T15:15:28Z` | `MERGED` | Stage P05a-B UI/session/strings wiring (`EpubUiState`, `EpubSessionController`, `EpubSessionRuntime`, `TranslateViewModel`, `MainActivity` `OpenDocument`, `EpubScreen` custom skills picker/import/delete/confirmation dialogs, 16 `values` + `values-my` strings, `EpubCustomSkillSessionTest`, `BookUiScreenTest`). |

---

## 2. Pre-Merge & Post-Merge CI, CodeQL, and M1 Debug APK Verification

| Scope | Commit SHA | `CI` Run ID / Conclusion | `CodeQL` Run ID / Conclusion | `SkimLingo M1 debug APK` Run ID / Conclusion | Notes |
| :--- | :--- | :--- | :--- | :--- | :--- |
| PR `#16` | `5da46c5c465c36ff7bdde55b88c0d5830f2da268` | `52131580165` (`success`) | `52131576031` (`success`) | - | `ci.yml` incl. Robolectric UI, SBOM, 16 KB alignment. |
| PR `#17` | `e4f84a2fe837d927462cef5b4c06a5e4f3b15398` | `52146625318` (`success`) | `52146622940` (`success`) | - | Includes Robolectric `AboutScreenTest` & `make_brand.py --check`. |
| PR `#18` | `94f2474637629ff67945a51675b4a3ac6459a30f` | `52172082407` (`success`) | `52172076654` (`success`) | - | Includes Robolectric `BookUiScreenTest` & asset ASCII check. |
| PR `#19` | `2f2f825415260213f1416ff8fae447ebb8e1768b` | `52225271721` (`success`) | `52225269876` (`success`) | - | Workflow-only change in `.github/workflows/skimlingo-m1-apk.yml`. |
| `main` (post-PR `#19`) | `0cef1e045385f86d953879b1ca1ec19f29288eff` | `52226484354` (`success`) | `52226484092` (`success`) | `52226484432` (`success`) | Artifact `skimlingo-m1-debug-apk` ID `18022860917` (`19,832,470` bytes). |
| PR `#20` | `363b7f8265b8f2584a8695eda23617b5cc04fdcc` | `52226546205` (`success`) | `52226535485` (`success`) | `52226537890` (`success`) | Includes Robolectric `HomeScreenTest`; artifact `18023031325` (`19,836,767` bytes). |
| `main` (post-PR `#20`) | `c23c9f9f38711d559fd9a510e6e326a9dba15d40` | `52230746140` (`success`) | `52230745363` (`success`) | `52230746186` (`success`) | Artifact `18022714626` (`19,836,751` bytes). |
| PR `#21` | `19f2491b57297b565182595427ba992bae8a407f` | `52231906457` (`success`) | `52231903368` (`success`) | - | Docs-only handoff PR (`STATUS.md`, `HANDOFF.md`, `docs/DEBT_AND_DEFERRED.md`). |
| `main` (post-PR `#21`) | `0fc3e1114a6d7aa6692e34419ebc68a9edc86acf` | `52233822232` (`success`) | `52233821483` (`success`) | `52233822159` (`success`) | Post-merge `main` checks green. |
| PR `#22` | `4d3f1954a58d57c52847539c7504365327c38f3d` | `52237919368` (`success`) | `52237915018` (`success`) | `52237920196` (`success`) | Includes Robolectric `CloudSettingsScreenTest`; artifact `18027600924` (`19,846,708` bytes). |
| `main` (post-PR `#22`) | `558dea62a0c00fffbd0e2bd07ebb7e95834d6751` | `52241563995` (`success`) | `52241564165` (`success`) | `52241564074` (`success`) | Artifact `18026864446` (`19,846,685` bytes). |
| PR `#23` | `70d8abb338949a034e372ed0bd2f401207e33e61` | `52250214807` (`success`) | `52250209842` (`success`) | `52250214216` (`success`) | Includes `CloudSegmentRetranslateTest` & Robolectric `BookUiScreenTest`; artifact `18031432052` (`19,856,722` bytes). |
| `main` (post-PR `#23`) | `61ecb32eedc6157793bc6b95ac442c4a45a41f4b` | `52259342025` (`success`) | `52259340478` (`success`) | `52259342073` (`success`) | Artifact `skimlingo-m1-debug-apk` ID `18035790748` (`19,856,714` bytes). |
| PR `#24` | `3141565f948df60174d58ce3cebfa86f3d11e2e9` | `52261472766` (`success`) | `52261467753` (`success`) | - | Docs-only handoff PR (`STATUS.md`, `HANDOFF.md`, `docs/DEBT_AND_DEFERRED.md`). |
| `main` (post-PR `#24`) | `eb599162b15efac38e10f345501e590c467a7873` | `52262827685` (`success`) | `52262826920` (`success`) | `52262827675` (`success`) | Post-merge `main` checks green. |
| PR `#25` | `e2351a375a6b4659703eb7a779cf92e9db274b89` | `52267290105` (`success`) | `52267286528` (`success`) | `52267290556` (`success`) | Includes `ReviewPlaceholderDisplayTest`, Robolectric `BookUiScreenTest`, & `make_brand.py --check`; artifact `18038616917` (`19,860,737` bytes). |
| `main` (post-PR `#25`) | `7aec3c23c5cbd12711f03a9afd55e8289b20c155` | `52279139234` (`success`) | `52279138926` (`success`) | `52279139218` (`success`) | Artifact `skimlingo-m1-debug-apk` ID `18043786381` (`19,860,735` bytes). |
| PR `#26` | `e2c4c508d1915a43a3e9cf3ab1f2b927b3546eff` | `52280689698` (`success`) | `52280685370` (`success`) | - | Docs-only handoff PR (`STATUS.md`, `HANDOFF.md`, `docs/DEBT_AND_DEFERRED.md`). |
| `main` (post-PR `#26`) | `ed41831a73a2c547ce31562dd2cba67c661b9c67` | `52283044600` (`success`) | `52283046177` (`success`) | `52283044602` (`success`) | Post-merge `main` checks green. |
| PR `#27` | `1ca60cf077e1ccfad1bb0bee811550bb6f7098bb` | `52289495547` (`success`) | `52289489700` (`success`) | `52289494618` (`success`) | Includes `ValuesMyLocalizationTest`, `LanguagePairTest`, & CI `make_brand.py --check`; artifact `18047167472` (`19,871,479` bytes). |
| `main` (post-PR `#27`) | `3699af66f9d2036729cdf042e28703c1f597742f` | `52296271458` (`success`) | `52296269215` (`success`) | `52296270278` (`success`) | Post-merge `main` checks green. |
| PR `#28` | `6c2f8110cf78281ef919f208a59181029f6e395c` | `52302295091` (`success`) | `52302288797` (`success`) | - | Stage P05a-A pure-JVM `UserCloudSkillStoreAndRouterTest`, `:app:lintDebug`, & `flake8`. |
| `main` (post-PR `#28`) | `58e28a9186d28bcbf66564020f3e611d24bf0f83` | `52306280230` (`success`) | `52306280319` (`success`) | `52306280283` (`success`) | Post-merge `main` checks green. |
| PR `#29` | `1141d1286591a6d49e59d0a4afa399267121149f` | `52314602108` (`success`) | `52314595184` (`success`) | `52314602412` (`success`) | Includes `EpubCustomSkillSessionTest`, Robolectric `BookUiScreenTest`, & `ValuesMyLocalizationTest`; artifact `18059550193` (`19,908,300` bytes). |

---

## 3. Post-Merge `main` Workflow Runs (`ac76ed1ece2d521af2ba33623d4306d56f060a27`)

All post-merge runs for PR `#29` completed cleanly:

| Workflow | Run ID | Status | Conclusion | Head SHA |
| :--- | :--- | :--- | :--- | :--- |
| `CodeQL` | `52323791113` | `completed` | `success` | `ac76ed1ece2d521af2ba33623d4306d56f060a27` |
| `CI` | `52323791825` | `completed` | `success` | `ac76ed1ece2d521af2ba33623d4306d56f060a27` |
| `SkimLingo M1 debug APK` | `52323792029` | `completed` | `success` | `ac76ed1ece2d521af2ba33623d4306d56f060a27` |

- **Post-merge `main` M1 APK Artifact:** `skimlingo-m1-debug-apk` ID `18063035714`, size `19,908,298` bytes, `expired: false`, digest `sha256:defdf93ea78f049ac8dc192d9976fa56bed941736d2a4919ee8df3680d47676a`.

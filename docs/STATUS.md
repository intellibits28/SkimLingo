# SkimLingo Repository Status

- **Canonical status file.** Root [STATUS.md](../STATUS.md) points here.
- **Repository:** `intellibits28/SkimLingo` (`ai.skimlingo.app`)
- **Project status:** **Resting after `v0.2.0-beta.4`** apart from owner-initiated fix `PR #43` (`2027-01-02`, merged to `main` `c83b9ff2c29000b7255fa1754001d7cac95d82ed`; docs synced through `PR #44` on `main` `c69a0901d07d06dba3484846e51dd8b6406dbb77`)
- **Latest published prerelease:** [`v0.2.0-beta.4`](https://github.com/intellibits28/SkimLingo/releases/tag/v0.2.0-beta.4) (tag commit `85bde6b62c29056c9cc6a8983539fd550fcfee57`, published `2026-12-30`; **no new release was made for PR #43, so the published `v0.2.0-beta.4` APK does not contain the PR #43 fix**; preceding prerelease: [`v0.2.0-beta.3`](https://github.com/intellibits28/SkimLingo/releases/tag/v0.2.0-beta.3), `57ef028`, published `2026-12-29`)

---

## 1. Current Capabilities (Delivered through PR #43 / `main` `c83b9ff`)

1. **Offline Local Mode (Default privacy model):**
   - Runs `VoxNexus-MT-0.6B` Q4_0 GGUF locally via `voxnexus-mt.cpp` with zero network traffic.
   - Single-text streaming + `Stop`, `Import model` (`.gguf` 4-byte magic check + `ModelIntegrityVerifier` SHA-256 verification), and `Delete imported model?` confirmation in `About` with live `EngineRepository` reload (PR `#17`).
   - Fresh-install default language pair switched to `English -> Myanmar` (`en -> my`, PR `#27`).

2. **Optional Cloud Mode (BYOK):**
   - Supports `GEMINI`, `OPENAI`, `OPENROUTER`, and `CUSTOM` (`https`) providers via `HttpURLConnection` (`CloudTransport.kt`).
   - Hardware-backed `SecretKeyStore` (`EncryptedSharedPreferences` + Android Keystore, `android:allowBackup="false"`), masked UI key cards (`\\u2022\\u2022\\u2022\\u2022` + last 4 chars only when length >= 12), blank-on-edit dialog, non-destructive off-main-thread legacy migration, and BYOK key onboarding wizard (`"Don't have an API key? Get one."`, clipboard clear CTA, PR `#16` and PR `#36`).
   - Explicit per-target `Cloud consent` bound to `(providerId, modelId, endpointHash, credentialMarker)`, `Test connection` with persisted `Last ping` latency card (PR `#22`), provider-reported token usage counters, strict target pinning (`FallbackGuard`, no silent fallback), capacity backoff (`429`/`503`), and explicit `OUTCOME_UNKNOWN` manual recovery.
   - Output sanitization strips leaked `<thought>...</thought>` / `</thought>` reasoning prefixes and canonicalizes Myanmar combining marks via UTN #11 `MyanmarUnicodeNormalizer` (preserving `U+103A U+102F` contractions such as `kywan-nup`, Kinzi, stacked consonants, and `X<TYPE><N>X` placeholders, PR `#20`, PR `#38`, PR `#40`).
   - Home Single-Text Cloud (`composeSingleText` v2, PR `#43`) fixes the `2027-01-01` task-adherence defect (`gemini-flash-lite-latest` answered the source question instead of translating it and rendered `"about me"` as `XEM1X`): adds deterministic `<source_text>` delimitation (`selectSingleTextTag`), an explicit data-only translation contract, conditional boundary-aware placeholder guidance without unmatched `XEM1X` priming, Option 2A narrow outer-wrapper unwrap, and exact multiset validation (`SingleTextOutputValidator` + fail-closed localized `cloud_error_placeholder_mismatch`). `OpenAiCompatibleAdapter.kt` stayed locked (no temperature change), Book Cloud (`PromptComposer.compose()` hash `97bd080ca91521ce1bdefeb68c409fe12f87656c5763c5d85a096271e1ad1fc0` byte-identical) and Local VoxNexus stayed unchanged, and the owner device smoke-test PASSED on `Xiaomi Mi 11 Lite 5G NE` with the original reproducer (faithful Burmese translation, zero `XEM1X` leakage, no pronoun inversion).

3. **Book & Document Pipeline (`.epub`, `.md`, `.txt`):**
   - DRM-free reflowable `.epub` intake/export (archive/XML safety caps, bilingual or translation-only, conditional SIL OFL `Noto Sans Myanmar` font embedding for `my`), Markdown front-matter & paired delimiter protection, and TXT encoding detection + webpage unwrap.
   - Script-aware chunking (`CHUNKING_VERSION = 3`, `180` est. tokens), depth-3 halving retry, emphasis-placeholder fallback retry + marker repair (`PROCESSING_VERSION = 2`), per-chapter Import Notes for preserved-by-design blocks, unified Pre-export Summary with read-only `failedCountsByError` grouping (PR `#39`), and validated temp-file atomic export replacement.
   - Room persistence (`book_jobs`, `segment_states`, `translation_cache`, `glossary_entries`), foreground notification controls (`Pause` / `Resume` / `Stop`), thermal auto-pause, per-pair glossary + JSON import/export, 11 deterministic QA checks (sentence-final Burmese register mix, CJK leakage flag, literal `U+25CC` & orphan mark flags, PR `#38` and PR `#40`), `Review segments` with display-only sentinel badges (PR `#25`), and Local + Cloud single-segment `Re-translate` with full chunk drain & stale `RESPONSE_RECEIVED` cleanup (PR `#23` and PR `#38`).

4. **Cloud Book Skills (`P-05a`), Localization & Release Status:**
   - Guarded bundled Sagar skills (`cnovel-common-v1.txt` tail + explicit 4-layer gate on `sagar-style-mya-than-tint`, PR `#18`) plus validated user-imported `.md`/`.txt` custom skills (`custom-<slug>`, max `32 KB`, max `20` stored skills, per-selection opt-in confirmation, PR `#28` and PR `#29`).
   - Complete `values-my` Burmese UI localization (`PR #27`), accurate About -> Privacy BYOK disclosure (`PR #35`), bilingual `README.md` / `README.my.md`, Myanmar User Guide `docs/USER_GUIDE.my.md` with Cloud quota/rate-limit guidance (`PR #37`, `PR #39`), and deferred batch retry / reader-TTS (`docs/DEFERRED.md`).

---

## 2. Signed Prerelease `v0.2.0-beta.4` (Verified Facts)

- **Release currency note:** Tag `v0.2.0-beta.4` remains at `85bde6b62c29056c9cc6a8983539fd550fcfee57` -- **no new release was made for PR #43, so the published `v0.2.0-beta.4` APK does not contain the PR #43 fix**.
- **Workflow run:** `.github/workflows/release.yml` run `52705051676`, artifact `skimlingo-signed-release` (ID `18220544666`), tag commit `85bde6b62c29056c9cc6a8983539fd550fcfee57`
- **APK metadata:** `ai.skimlingo.app`, `versionCode 200007`, `versionName 0.2.0-beta.4`, `minSdk 28`, `targetSdk 36`, `arm64-v8a` only (R8 minified)
- **APK Signature Scheme v3 certificate SHA-256:** `4D:53:7F:5E:8B:F0:4F:7C:11:09:5A:1A:CA:67:29:65:43:8F:5C:68:65:D5:52:A3:7E:0A:E8:0F:77:68:9B:D7`

| Asset | Size (bytes) | SHA-256 |
| --- | ---: | --- |
| `SkimLingo-v0.2.0-beta.4-arm64-v8a-release.apk` | 9,147,982 | `98a8fdf6443488619377e3a611e4b6a5b43ac171d445cee10f296eeaf1c58120` |
| `SkimLingo-v0.2.0-beta.4.cdx.json` | 46,139 | `0c07253eac96426f6c0cf4d59af37496e0d85c4622ba335f85cef6f1e30e408c` |
| `SkimLingo-v0.2.0-beta.4-symbols.zip` | 14,471,378 | `0eb1bde9f4104182fca571b5ef1804164d128abb6db8ce3bfffa0e2ed2307d` |
| `SHA256SUMS.txt` | 313 | `888c8f46cea040c961a19f3715365b23aacce3dc3c64f990a7958e4cd6b6f6f2` |

- **Preceding prerelease (`v0.2.0-beta.3`, `2026-12-29`):** `.github/workflows/release.yml` run `52491510444`, artifact `18132727199`, tag commit `57ef02890388e20f37f2666977adc20b19a357a1`, APK `1552896c1b1d9a45bf5c754633fb369b37f0400f152e79d1173bc49318087838`.

---

## 3. Closed PR Ledger (`#16` - `#44` & Post-Merge `main` Runs)

| PR | Branch | Merged To (`main`) | Scope | Pre-Merge Checks |
| --- | --- | --- | --- | --- |
| `#16` | `i9-settings-ux` (`5da46c5`) | `020b203` | `SecretKeyStore`, Cloud wizard, migration | CI `52131580165`, CodeQL `52131576031` |
| `#17` | `stage1-delete-model` (`e4f84a2`) | `101e649` | `Delete imported model?` + live reload | CI `52146625318`, CodeQL `52146622940` |
| `#18` | `stage2-sagar-skills` (`94f2474`) | `876fcdf` | Bundled Sagar skills + 4-layer MTT gate | CI `52172082407`, CodeQL `52172076654` |
| `#19` | `fix-m1-apk-workflow` | `0cef1e0` | Align `skimlingo-m1-apk.yml` `INTERNET` allowlist | CI + CodeQL green |
| `#20` | `polish-cloud-ux` | `c23c9f9` | Cloud Home copy, `</thought>` strip, Local `No model` card | CI, CodeQL, M1 APK green |
| `#21` | `docs-handoff-pr16-pr20` (`19f2491`) | `0fc3e11` | Handoff docs sync (`#16`-`#20`) | CI + CodeQL green |
| `#22` | `polish-ping-latency` (`4d3f195`) | `558dea6` | Persisted `Last ping` card + invalidation | M1 APK `52237920196` |
| `#23` | `polish-segment-retranslate` (`70d8abb`) | `61ecb32` | Cloud segment `Re-translate` + inline pause UI | M1 APK `52250214216` |
| `#24` | `docs-handoff-pr22-pr23` (`3141565`) | `eb59916` | Handoff docs sync (`#22`-`#23`) | CI + CodeQL green |
| `#25` | `polish-review-placeholder-display` (`e2351a3`) | `7aec3c2` | Display-only sentinel badges in `Review segments` | M1 APK `52267290556` |
| `#26` | `docs-handoff-pr24-pr25` (`e2c4c50`) | `ed41831` | Handoff docs sync (`#24`-`#25`) | CI + CodeQL green |
| `#27` | `feat-values-my-en-my-default` (`1ca60cf`) | `3699af6` | `values-my` UI localization + `en -> my` default | M1 APK `52289494618` |
| `#28` | `feat-p05a-custom-cloud-skills` (`6c2f811`) | `58e28a9` | Stage P05a-A validator, store, router | CI `52302295091`, CodeQL `52302288797` |
| `#29` | `feat-p05a-b-custom-skill-ui` (`1141d12`) | `ac76ed1` | Stage P05a-B custom skill import/delete UI + strings | M1 APK `52314602412` |
| `#30` | `docs-handoff-pr27-pr29` (`134204a`) | `a6d3e1a` | Handoff docs sync (`#27`-`#29`) | CI `52444028328`, CodeQL `52444025674` |
| `#31` | `feat-signed-release-tooling` (`9c174bd`) | `7004583` | `release.yml` + `make_release.py` migration | CI `52451615736`, CodeQL `52451613464` |
| `#32` | `fix-apksigner-v3-digest` (`f103a4e`) | `9051005` | Widen `apksigner` SHA-256 regex | CI `52462693879`, CodeQL `52462692696` |
| `#33` | `fix-apksigner-v3-prefix` (`859fed2`) | `e8dc321` | Handle `V3.0 Signer:` prefix in `apksigner` output | CI `52469177476`, CodeQL `52469172464` |
| `#34` | `release-v0.2.0-beta.3-changelog` (`b8912e7`) | `57ef028` | `CHANGELOG.md` `0.2.0-beta.3` release entry | CI `52488911309`, CodeQL `52488907954` |
| `#35` | `docs-about-privacy-byok` (`7f397d2`) | `394e686` | `privacy_summary` + `PRIVACY.md` BYOK accuracy | CI `52497671625`, CodeQL `52497667092` |
| `#36` | `feat-byok-onboarding-ux` (`aab8c03`) | `da57f05` | BYOK key guide sheet + clipboard clear CTA | CI `52504813559`, CodeQL `52504807295` |
| `#37` | `docs-realignment-bilingual-readme` (`42bdaa1`) | `ceb1ddc` | Docs realignment, EN/MY README, MY User Guide, `.my.md` CI exemption | CI `52533115157`, CodeQL `52533111303` |
| `#38` | `fix-burmese-retranslate-and-shaping` (`5968962`) | `48d71f1` | Chunk confirmation drain, stale `Re-translate` cleanup, UTN #11 normalizer, register-mix fix | CI `52561578083`, CodeQL `52561573479` |
| `#39` | `feat-cloud-quota-ux-diagnostics` (`468852d`) | merged (`dddab78`) | Quota UX docs + read-only `failedCountsByError` grouping | CI `52694470570`, CodeQL `52694462118` |
| `#40` | `fix-myanmar-qa-and-contraction-normalizer` (`d059b0f`) | `dddab78` | `kywan-nup` (`U+103A U+102F`) guard + CJK & orphan-mark QA flags | CI `52696406436`, CodeQL `52694402587` |
| `#41` | `release-v0.2.0-beta.4-docs` (`8284ac8`) | `85bde6b` | `v0.2.0-beta.4` changelog + status docs sync | CI + CodeQL green |
| `#42` | `docs-readme-beta4` (`4f18901`) | `34534f4` | Update `README.md` / `README.my.md` to `v0.2.0-beta.4` | CI `52715904265`, CodeQL `52715899415` |
| `#43` | `fix-single-text-cloud-task-adherence` (`02ae0ff`) | `c83b9ff` | Single-Text Cloud v2 data framing + multiset validation | CI `53250360913`, CodeQL `53250358111` |
| `#44` | `docs-sync-pr41-pr43` (`eab7526`) | `c69a090` | Sync `CHANGELOG`, `STATUS`, `HANDOFF`, and `DEFERRED` through PR `#43` | CI `53254363382`, CodeQL `53254361200` |

- **Post-merge `main` (`c83b9ff2c29000b7255fa1754001d7cac95d82ed`) runs:**
  - `CI`: `53252751025` (`completed` / `success`)
  - `SkimLingo M1 debug APK`: `53252750984` (`completed` / `success`, artifact ID `18447416888`)
  - `CodeQL`: `53252748122` (`completed` / `success`)
- **Preceding `main` runs (`dddab78` / `34534f4`):** `CI` `52699229660` / `52717456636`, `SkimLingo M1 debug APK` `52699229572` / `52717456317`, `CodeQL` `52699229853` / `52717455446` (`completed` / `success`)

---

## 4. Evidence Reports Archive (Stored Outside Git in Downloads)

Full hardware gate and verification reports live under `~/storage/downloads/SkimLingo/` (referenced by SHA-256 hash rather than copied into Git):

| Report | SHA-256 |
| --- | --- |
| `skimlingo-pr16-merged-2026-12-27.md` | `6ca41fab27db8244c704339545fc599d45bcde776b984cd4408e0212f6e6355b` |
| `skimlingo-stage1-merged-2026-12-28.md` | `efd99532117cf7eb425603501ec5fe0e2acdc4643a8c34be1550cd032973d658` |
| `skimlingo-stage2-merged-2026-12-28.md` | `9c9c4a5e2025fe37d18b410c59be7ef7accf32b2df3b9be03db231ea7d89bd6e` |
| `skimlingo-polish-cloud-ux-merged-2026-12-28.md` | `55dcdbe2e7a0580ab800848ba82aad79b4e11337b14fd7a33b6fb7e3ae38ba76` |
| `skimlingo-ping-latency-merged-2026-12-28.md` | `21377bd132989af3873782445ce61cece719bd24dfca73c3dd4ec08eecb25e6a` |
| `skimlingo-retranslate-merged-2026-12-28.md` | `887488ee4f0bd4a98248a54fea83805997c397de225c6170ba42bb5052473ed6` |
| `skimlingo-xcode1x-display-merged-2026-12-28.md` | `5ef5d1a86259aebcc7253b2bd6d0283d358e43fd8658154110f80f8197aa0c28` |
| `skimlingo-values-my-en-my-merged-2026-12-28.md` | `4d0cf6e6ea21fc67be1ba77a819f1db59d60116da7a1ebbaa84c06fb5c2472fc` |
| `skimlingo-p05a-a-merged-2026-12-28.md` | `77891ac7f0f7ec024c55bcdb69dc892123dfaaac86b0ef9adccb9e2a4150f4f7` |
| `skimlingo-p05a-b-merged-2026-12-28.md` | `87a1bb12b15638b2f7f455c5bafa2577c63e3562cfd044ddc6a8f9476f7187b` |
| `skimlingo-signed-release-merged-2026-12-29.md` | `db34e1e1d285a8d92a7e07bc3cc35e749f1f0aa9124163aa2230b22f8752a0fb` |
| `skimlingo-beta4-prerelease-publish-report-2026-12-30.md` | `f80d3638a37a2303e0ca022ac254a6d358d257a2b854d8b3a68787e671e85ed8` |
| `SINGLE_TEXT_CLOUD_REMEDIATION_DESIGN_REV3.md` | `8360b32ff50d45f32931de66f27d0080f2e4d62c3643eb45674ead23c627f2d5` |
| `skimlingo-single-text-remediation-pr43-merged-2027-01-02.md` | `c38d5475b74fc6ac345f5da6db3d9b7c6e301475bb25fc2315b729e95f5dc131` |

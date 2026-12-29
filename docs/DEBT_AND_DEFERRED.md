# Technical Debt and Deferred Backlog

- **Last Updated:** `2026-12-29`
- **Aligned With `main`:** `ac76ed1ece2d521af2ba33623d4306d56f060a27` (PRs `#16` - `#29` merged)

---

## 1. Resolved Items (PRs `#17` - `#29`)

| Item | Status | Resolved In | Implementation Notes |
| :--- | :--- | :--- | :--- |
| `P-05a` user-imported custom Cloud skills | `RESOLVED` | PR `#28` (`58e28a9`), PR `#29` (`ac76ed1`) | Stage P05a-A added `UserCloudSkillValidator.kt` (Option B schemas, streaming `32_768`-byte cap, strict UTF-8, control-char & section-header anti-spoofing, reserved-ID protection, `24_000`-char/`8_000`-token caps, `custom-<slug>` normalization), `UserCloudSkillStore.kt` (`noBackupFilesDir/cloud/user_skills/`, atomic write, `MAX_IMPORTED_SKILLS = 20`), `CloudSkillRouter.kt` `custom-` routing (`SurfaceBlocked` on single-text), and `UserCloudSkillStoreAndRouterTest.kt`. Stage P05a-B wired `EpubUiState`, `EpubSessionController` (`busy` guards, no auto-select on import, `onLanguagePairChanged` reset), `EpubSessionRuntime`, `TranslateViewModel`, `MainActivity`, `EpubScreen` picker/import/delete/confirmation dialogs, 16 `values` + `values-my` strings, `EpubCustomSkillSessionTest.kt`, and Robolectric `BookUiScreenTest.kt` without touching `PromptComposer` or `TranslationCacheKeys`. |
| `values-my` localization + `en -> my` default pair | `RESOLVED` | PR `#27` (`3699af6`) | Added `app/src/main/res/values-my/strings.xml` (`313` translatable strings + `2` plurals, pure Unicode Myanmar), `<locale android:name="my" />` in `locales_config.xml`, `is_myanmar_script` system-fallback exemption in `tools/brand/make_brand.py`, switched `LanguagePair.DEFAULT` to `LanguagePair("en", "my")`, updated `UiLogicTest.kt`, and added `ValuesMyLocalizationTest.kt` (`privacy_summary` lock preserved). |
| `Review segments` `XCODE1X` placeholder display polish | `RESOLVED` | PR `#25` (`7aec3c2`) | Added pure-Kotlin `ReviewPlaceholderDisplay.kt` mapping allowlisted `X<TYPE>[END]<N>X` tokens to readable badges (`[code N]`, `[bold N]`/`[/bold N]`, etc.), updated `EpubReviewScreen.kt` read-only `SOURCE`/`TRANSLATION` rendering (`reviewAnnotatedText`) while preserving raw sentinel tokens + `epub_review_placeholder_edit_hint` in `Edit`, and added `ReviewPlaceholderDisplayTest.kt` + Robolectric `BookUiScreenTest.kt` tests with zero changes to QA, export, or `TranslationCacheKeys`. |
| Cloud segment-level `Re-translate` in `Review segments` | `RESOLVED` | PR `#23` (`61ecb32`) | Enabled `AppMode.CLOUD` in `EpubSessionController.retranslateSegment` (`cloudPersistence` `cacheEnabled = false`, `selectedCloudSkillId` / opt-in gate, `confirmPersisted()`, `pausedRetranslateBlockId` single-segment retry routing, `CloudPause`/`CANCELLED` guard so `FLAGGED`/`FAILED`/`EDITED` are never overwritten to `PENDING`, live `recomputeProgress` summary refresh) and wired inline `CloudPause`/error UI in `EpubReviewScreen.kt` + `MainActivity.kt` (`CloudSegmentRetranslateTest.kt`, `BookUiScreenTest.kt`). |
| `Ping` latency & stale-check persistence on connected card | `RESOLVED` | PR `#22` (`558dea6`) | Added non-secret `CloudPingStatusStore.kt` keyed by `profile.id` with target-fingerprint validation `(providerId, endpointHash, modelId, credentialMarker)`, `ProviderCardUiState.lastPingLatencyMs`, `CloudSettingsController` invalidation/cleanup, `vnmt.cloudLastPing` card line, and dialog draft reset/carry-over (`CloudPingStatusStoreTest.kt`, `CloudSettingsScreenTest`). |
| Reasoning / `</thought>` output leakage (`gemma-4-26b-a4b-it`) | `RESOLVED` | PR `#20` (`c23c9f9`) | Added pure-Kotlin `CloudOutputSanitizer.kt` and wired into `OpenAiCompatibleAdapter.kt` (`parseSuccess`) for both single-text and book Cloud paths, preserving fenced code, inline code, Markdown, and placeholders (`CloudOutputSanitizerTest.kt`). |
| Cloud tab header & empty-state offline copy | `RESOLVED` | PR `#20` (`c23c9f9`) | Split `HomeScreen.kt` header, subtitle, empty-state copy, and status badge by `AppMode` using ASCII strings (`home_title_cloud`, `home_subtitle_cloud`, `empty_subtitle_cloud`, `status_cloud`) in `strings.xml` + `HomeScreenTest`. |
| Local `No model` card polish after live delete | `RESOLVED` | PR `#20` (`c23c9f9`) | `TranslateViewModel.kt` clears stale local output/stats on `ModelState.NoModel` (leaving Cloud output intact), and `HomeScreen.kt` renders a clean `No model yet` + `Import model` guidance card (`vnmt.noModelCard`). |
| M1 debug APK workflow blocking `android.permission.INTERNET` | `RESOLVED` | PR `#19` (`0cef1e0`) | Updated `.github/workflows/skimlingo-m1-apk.yml` to block only `RECORD_AUDIO` and allow `INTERNET` matching `.github/workflows/ci.yml`. |
| In-app Delete imported model control + live reload | `RESOLVED` | PR `#17` (`101e649`) | Added `Delete imported model?` confirmation dialog in `AboutScreen.kt` + `ModelStore.deleteImported()` + serialized reload under `EngineRepository.loading.withLock`. |

---

## 2. Deferred & Backlog Items (Open)

| ID / Area | Priority | Summary & Scope Notes |
| :--- | :--- | :--- |
| `values-zh` / `values-b+zh+Hant` localization parity | Low | `values/strings.xml` still contains `tools:ignore="MissingTranslation"` entries not yet translated into `values-zh/strings.xml` and `values-b+zh+Hant/strings.xml` (`values-my` reached 1:1 parity in PR `#27`). Any Chinese translation pass must keep `make_brand.py --check` (`song_serif.otf` CJK subset) green. |
| Myanmar `VoxTheme.kt` `letterSpacing` inspection on other devices | Low | `PR #27` and `PR #29` rendered cleanly with zero truncation on `Xiaomi Mi 11 Lite 5G NE` with `VoxTheme.kt` unchanged; revisit `VoxType.button` / `VoxType.section` `letterSpacing` only if device testing on other OEMs shows Myanmar vowel/medial splitting. |
| Beta release / end-to-end packaging check | Medium | Post-`P-05a` follow-up to run a fresh signed/beta verification pass (release APK, SBOM, 16 KB alignment, end-to-end Cloud custom-skill + glossary + export validation) before cutting a tagged build. |

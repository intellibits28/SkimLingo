# Technical Debt and Deferred Backlog

- **Last Updated:** `2026-12-28`
- **Aligned With `main`:** `7aec3c23c5cbd12711f03a9afd55e8289b20c155` (PRs `#16` - `#25` merged)

---

## 1. Resolved Items (PRs `#17` - `#25`)

| Item | Status | Resolved In | Implementation Notes |
| :--- | :--- | :--- | :--- |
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
| `values-my` localization | Medium | Translate the newly added Cloud settings, Delete Model confirmation, Cloud book skill picker, Cloud Home, and review placeholder edit hint strings (currently using `tools:ignore="MissingTranslation"` in `app/src/main/res/values/strings.xml`) into `app/src/main/res/values-my/strings.xml` (exempt from CI ASCII check, must pass `make_brand.py --check` / `song_serif.otf` coverage). |
| `P-05a` user-imported custom skills | Low / Guarded | Currently intentionally blocked: `CloudSkillCatalog.kt` allows only the 7 bundled Sagar skill slugs with `sagar-style-mya-than-tint` strictly gated. Any future user-imported skill support requires prompt-injection boundary design, size/token caps, schema validation, and explicit consent UX. |

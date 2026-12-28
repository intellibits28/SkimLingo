# Technical Debt and Deferred Backlog

- **Last Updated:** `2026-12-28`
- **Aligned With `main`:** `c23c9f9f38711d559fd9a510e6e326a9dba15d40` (PRs `#16` - `#20` merged)

---

## 1. Resolved Items (PRs `#17` - `#20`)

| Item | Status | Resolved In | Implementation Notes |
| :--- | :--- | :--- | :--- |
| Reasoning / `</thought>` output leakage (`gemma-4-26b-a4b-it`) | `RESOLVED` | PR `#20` (`c23c9f9`) | Added pure-Kotlin `CloudOutputSanitizer.kt` and wired into `OpenAiCompatibleAdapter.kt` (`parseSuccess`) for both single-text and book Cloud paths, preserving fenced code, inline code, Markdown, and placeholders (`CloudOutputSanitizerTest.kt`). |
| Cloud tab header & empty-state offline copy | `RESOLVED` | PR `#20` (`c23c9f9`) | Split `HomeScreen.kt` header, subtitle, empty-state copy, and status badge by `AppMode` using ASCII strings (`home_title_cloud`, `home_subtitle_cloud`, `empty_subtitle_cloud`, `status_cloud`) in `strings.xml` + `HomeScreenTest`. |
| Local `No model` card polish after live delete | `RESOLVED` | PR `#20` (`c23c9f9`) | `TranslateViewModel.kt` clears stale local output/stats on `ModelState.NoModel` (leaving Cloud output intact), and `HomeScreen.kt` renders a clean `No model yet` + `Import model` guidance card (`vnmt.noModelCard`). |
| M1 debug APK workflow blocking `android.permission.INTERNET` | `RESOLVED` | PR `#19` (`0cef1e0`) | Updated `.github/workflows/skimlingo-m1-apk.yml` to block only `RECORD_AUDIO` and allow `INTERNET` matching `.github/workflows/ci.yml`. |
| In-app Delete imported model control + live reload | `RESOLVED` | PR `#17` (`101e649`) | Added `Delete imported model?` confirmation dialog in `AboutScreen.kt` + `ModelStore.deleteImported()` + serialized reload under `EngineRepository.loading.withLock`. |

---

## 2. Deferred & Backlog Items (Open)

| ID / Area | Priority | Summary & Scope Notes |
| :--- | :--- | :--- |
| `values-my` localization | Medium | Translate the newly added Cloud settings, Delete Model confirmation, Cloud book skill picker, and Cloud Home strings (currently using `tools:ignore="MissingTranslation"` in `app/src/main/res/values/strings.xml`) into `app/src/main/res/values-my/strings.xml` (exempt from CI ASCII check, must pass `make_brand.py --check` / `song_serif.otf` coverage). |
| `P-05a` user-imported custom skills | Low / Guarded | Currently intentionally blocked: `CloudSkillCatalog.kt` allows only the 7 bundled Sagar skill slugs with `sagar-style-mya-than-tint` strictly gated. Any future user-imported skill support requires prompt-injection boundary design, size/token caps, schema validation, and explicit consent UX. |
| `Ping` latency & stale-check UX polish | Next PR 1 | Clear stale latency badges when endpoint/model changes, clarify timeout/HTTP failure diagnostics, and keep raw keys/tokens scrubbed without altering `CloudTransport.kt` or `SecretKeyStore.kt`. |
| Per-segment `Re-translate` action | Next PR 2 | Add a targeted re-translate action for single flagged/failed/kept-original book segments in the review UI without re-running entire chapters or overwriting manually edited segments. |

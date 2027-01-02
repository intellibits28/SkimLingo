# Deferred Items & Reopen Conditions

- **Canonical deferred tracker.** [docs/DEBT_AND_DEFERRED.md](DEBT_AND_DEFERRED.md) points here.
- Items marked `UNVERIFIED` below lack complete prior design/spec text in the repository and must be scoped via a read-only tree-walk before implementation.

---

## 1. Cloud Dispatch, Resilience & Recovery Gaps

| Item | Current Codebase State | Reopen Condition |
| --- | --- | --- |
| **Gap 2** (Fallback target selection) | `FallbackGuard.kt` explicitly leaves `fallbackProfile == null`; target mismatches block dispatch rather than switching providers or falling back to Local Mode. | Reopen only if owner approves a multi-profile explicit fallback setting with clear billing consent per target. |
| **Gap 3** (Home / single-text & DB sharing recovery) | `SingleTextCloudProvider.kt` documents DB sharing as closed for its scope; remaining Home Cloud recovery UX details beyond standard error/retry are `UNVERIFIED`. | Reopen on reproducible device trace showing lost Home Cloud request recovery state. |
| **Gap 4** (Job cancellation vs paused re-translate hazard) | `BlockStatus.CANCELLED` persistence overwrite hazard closed in PR `#23` (`EpubSessionController.kt`); remaining cancellation edge cases are `UNVERIFIED`. | Reopen if force-stop/cancel during in-flight Cloud retry writes inconsistent `segment_states`. |
| **Provider restart refresh** | Exact desired startup/foreground refresh behavior when provider profiles or key metadata change across process restarts is `UNVERIFIED`. | Reopen if device tests show stale provider card state after OS process kill or keystore rotation. |
| **Local-stop** | Exact requested enhancement beyond existing `Translator` cancel/stop in `HomeScreen` / `BookTranslationService` is `UNVERIFIED`. | Reopen with concrete reproducer showing sluggish or uninterruptible local GGUF stop. |
| **Kill / resume reset** | Behavior when an in-flight Local or Cloud job is process-killed and resumed from Room DB (`segment_states` / pending state reset rules) is `UNVERIFIED` beyond saved block recovery. | Reopen if device crash/kill test leaves blocks permanently wedged in an active/translating state. |
| **`G-01`** (Cloud/Gemini edge code) | No detailed `G-01` spec exists in current repository files (`UNVERIFIED`). | Require explicit owner problem statement and reproduction log before scoping a fix. |
| **`OR-06`** (OpenRouter / layer conflict priority) | `PromptComposer.kt` preserves fixed layer ordering (system/prompt, optional skill, segment) without special conflict-resolution precedence rules beyond no glossary pre-replacement. | Reopen if bundled or custom skills conflict measurably with core prompt instructions on evaluation fixtures. |
| **Single-text 96-request live A/B evaluation (`gemini-flash-lite-latest`)** | Single-text `v2` prompt delimitation and placeholder validation merged in PR `#43` (device smoke test passed); the 96-request live A/B evaluation protocol in Rev 3 Section 8 remains unexecuted. | Reopen only under separate explicit Owner quota authorization to measure `v1` vs `v2` task-adherence pass rates across all categories. |
| **Optional low-`temperature` Cloud adapter parameter** | `OpenAiCompatibleAdapter.kt` stays locked with zero `temperature` parameter in PR `#43` (Decision 3) to avoid HTTP 400 rejections on reasoning models. | Reopen only with `CapabilityDescriptor` (`G-09`) provider/model gating if authorized live evaluation shows residual stochastic drift. |

---

## 2. Book Mode, Glossary & Format Items

| Item | Current Codebase State | Reopen Condition |
| --- | --- | --- |
| **Per-book / per-mode clear** | Closing a book clears active UI session; no granular user action exists to purge cached segments for a single book or for one mode (`LOCAL` vs `CLOUD`) only without wiping shared Room tables. | Reopen when users report needing selective cache reset per book or per mode. |
| **Batch retry of failed segments (Part A Task 3)** | Read-only `failedCountsByError` grouping landed in PR `#39`; batch retry UI/dispatch is design-only (`~/storage/downloads/SkimLingo/skimlingo-cloud-quota-ux-report-2026-12-30.md`) and deferred after `v0.2.0-beta.4`. | Reopen only under an approved Scope Freeze implementing explicit `"may charge again"` confirmation, optional paused-request discard disclosure, and fail-closed stop on `OUTCOME_UNKNOWN`. |
| **In-app Reader & Myanmar TTS** | Evaluated SM Myanmar TTS (`word-by-word` synthesis) and decided NOT to adopt; no built-in book reader or TTS playback is included (`v0.2.0-beta.4` rests after release). | Reopen only if natural phrase-level offline or user-selected system TTS quality meets reading UX standards under a new Scope Freeze. |
| **Book glossary UI (per-book scoping)** | `EpubGlossaryScreen.kt` manages glossary terms scoped by `LanguagePair` (`source -> target`) plus JSON import/export; per-book glossary scoping (`bookId`) is `UNVERIFIED` / not implemented. | Reopen if multi-book translation workflows hit cross-book proper-noun collisions within the same language pair. |
| **Book-path direction layer** | `PromptComposer.compose(...)` intentionally omits an explicit direction sub-layer so canonical book prompt hashes stay locked (`97bd080ca91521ce1bdefeb68c409fe12f87656c5763c5d85a096271e1ad1fc0`). | Reopen only with explicit owner unlock of book prompt hash locks and bilingual regression evaluation. |
| **More input formats** | Only `.epub` (reflowable, DRM-free), `.md`, and `.txt` are supported (`FileFormat.EPUB`, `MARKDOWN`, `TXT`). PDF, DOCX, and fixed-layout EPUBs are out of scope. | Reopen only as a separate scoped milestone per container format after parser safety review. |
| **Target export format** | Exports always preserve the input container format (`.epub -> .epub`, `.md -> .md`, `.txt -> .txt`, bilingual or translation-only); cross-format export (e.g. `.epub -> .md`) is not implemented. | Reopen on repeated user demand for container conversion during export. |

---

## 3. Localization, Typography & Tooling Debt

| Item | Current State | Reopen Condition |
| --- | --- | --- |
| **`values-zh` / `values-b+zh+Hant` UI parity** | Verified clean of stale `privacy_summary` or `"no network access"` strings in Task 1; newer post-fork strings carry `tools:ignore="MissingTranslation"` in `values/strings.xml` and remain English in Chinese locales. | Reopen if targeting Simplified/Traditional Chinese beta releases. |
| **Multi-OEM Myanmar font check (`VoxTheme.kt`)** | `values-my` renders cleanly on `Xiaomi Mi 11 Lite 5G NE` with `VoxTheme.kt` untouched (`song_serif.otf` subset omits Myanmar script, falling back to system font). Behavior on non-Xiaomi OEMs / Samsung / Pixel `letterSpacing` is untested. | Reopen if screenshots on another OEM show Myanmar vowel clipping, overlap, or tofu boxes. |
| **Device test for `P-05a` token limits** | `MAX_IMPORTED_SKILLS = 20` and `32_768` bytes enforced in `UserCloudSkillStore` / `UserCloudSkillValidator`; per-request Cloud token cap or rate limiter UI is not added. | Reopen if real-book Cloud sessions trigger unexpectedly high token consumption with custom skills. |

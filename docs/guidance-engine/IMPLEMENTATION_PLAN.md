# Guidance Engine v2 — Implementation Plan

> Status: **IMPLEMENTED** (approved 2026-11-30 with decisions D1–D6 as proposed). Per-phase status: [`CURRENT_STATE.md`](CURRENT_STATE.md).
> Companion to [`CURRENT_STATE.md`](CURRENT_STATE.md) (Phase 0 discovery).

---

## 0. Baseline (2026-11-30, branch `saarthi-v3`, uncommitted working tree)

| Suite | Result |
|---|---|
| `backend: pytest -q` | **184 passed** |
| `backend: ruff check .` | clean |
| `backend: mypy --strict app` | clean (83 files) |
| `android: ./gradlew :app:testDebugUnitTest` | **91 tests, 0 failures** |
| `android: ./gradlew :app:verifyNoTeachModeInRelease` | pass |
| `mobile: flutter test` | **31 passed** |
| `mobile: flutter analyze` | no issues |

Gradle prints Flutter "support will soon be dropped" warnings for Gradle 8.14 / AGP 8.11.1 / Kotlin 2.2.20. They are not failures and are out of scope.

### 0.1 Where Phase 1 actually stands

An earlier session started Phase 1. The work is **uncommitted** (≈4.2k lines across 44 files).

| Item | State |
|---|---|
| JSON Schemas: `ScreenSpec`, `NodeMatcher`, extended `StepSpec` / `TargetSpec` / `Postcondition` / `Plan`, `NavGraphSubset` | Done |
| `scripts/gen_models.py` → Pydantic (`schemas.py`) + Kotlin (`Models.kt`) | Done |
| Backend `guidance_config.py`, Android `GuidanceConfig.kt` | Done (values only, nothing reads them yet) |
| 3 migrated recipes with en/ta/hi + `pre` / `post` / `goal_post` (`font_size_v2`, `display_font_size_v1`, `wifi_enable_v1`) | Done; covered by `tests/agent/test_step_contract_v2.py` |
| Backend legacy adapter (v1 → v2) | Done (`recipes/loader.py`) |
| `GET /v1/nav/graph-subset` | Done, **but unauthenticated** (see decision D2) |
| Android `RecipeAdapter` (v1/v2 parser) | Written + tested, **not wired** into `startGuidance` (still uses old `parseSteps`) |
| Android `BackendClient.fetchNavGraphSubset` | Written, **never called** |
| `app_version_range` | String (`"*"`); spec asks for `{min, max}` (decision D4) |

**Proposal:** finish and commit Phase 1 as the first commit, rather than redoing it.

---

## 1. Architecture direction

`SaarthiAccessibilityService.kt` is 2,179 lines and holds session state in ~40 mutable fields (`isTransitioningStep`, `preparingActive`, `recoveryBoundsPx`, …). Bolting the v2 logic into it would make it unmaintainable and untestable.

The plan moves all *decisions* into **pure Kotlin** classes with no Android types. They take an injected clock and plain data, so the JVM unit tests and the replay harness can drive them deterministically. The service shrinks to an **adapter**: it turns `AccessibilityEvent`s into plain inputs, and turns verdicts into overlay, TTS, and intent calls.

```
AccessibilityEvent ──► EventAdapter (service) ──► SettleDetector ──► onSettled(ScreenSnapshot)
                         │ click/long-click/text/scroll                    │
                         └──► ClickAttributor ───────────────┐             ▼
                                                             └──► PathVerifier.verify(...)  ──► Verdict
                                                                           │ (pure)
                                       HysteresisGate ◄────────────────────┘
                                             │
                                             ▼
                                   GuidanceStateMachine (sealed states, single source of truth)
                                             │ effects
                     ┌───────────────┬───────┴────────┬─────────────────┐
                     ▼               ▼                ▼                 ▼
              OverlayRenderer   Speech (TTS)   Intents (launch)   Backend (REPLANNING only)
```

New files (all under `mobile/android/app/src/main/kotlin/ai/saarthi/`):

| File | Responsibility | Pure? |
|---|---|---|
| `screen/ScreenSnapshot.kt` | On-device snapshot: windows + `WindowKind`, activity hint, title/toolbar nodes (never dropped by the cap), interactive nodes with flags, bounds, actions | yes |
| `screen/SnapshotBuilder.kt` | `AccessibilityNodeInfo` → `ScreenSnapshot`; two-pass collection so the toolbar survives the 600-node cap; `recycle()` on API < 33 | no (thin) |
| `screen/SignatureScorer.kt` | `score(ScreenSpec, ScreenSnapshot): ScoreResult` with weighted breakdown and bands | yes |
| `accessibility/SettleDetector.kt` | Quiet/cap timers, loading detection, exactly-once `onSettled` on one serialized dispatcher | yes (clock injected) |
| `resolve/ClickAttributor.kt` | `TAP_TARGET` / `TAP_OTHER` / `NONE`, with snapshot id and timestamp; text-changed (non-empty only) and scroll tracking | yes |
| `resolve/PathVerifier.kt` | The Phase 5 position-on-path algorithm → `Verdict` | yes |
| `resolve/HysteresisGate.kt` | 2-settle rule for wrong verdicts; immediate for correct ones | yes |
| `resolve/LocalNavGraph.kt` | Locate snapshot in cached `NavGraphSubset`; BFS forward route vs back distance | yes |
| `resolve/NavModeDetector.kt` | `navigation_mode` secure setting + SystemUI fallback | no (thin) |
| `resolve/EscalationLadder.kt` | 6-rung not-found ladder state | yes |
| `session/GuidanceStateMachine.kt` | Sealed states, transitions, redacted transition log, recovery counter, slow mode | yes |
| `session/GuidanceSessionController.kt` | Owns plan + state machine + verifier; emits effects; the service calls it | yes |
| `overlay/HighlightGate.kt` | Stale-highlight invariant (`snapshotId == latestSettled.id`) | yes |
| `debug/` (debug source set) | `SnapshotRecorder`, on-screen debug panel | debug only |

Existing code is **extended, not rewritten**. `StepResolver`'s 8 tiers, `PostconditionEvaluator`, `CardPlacement`, `resolveDialogDismissTarget()`, `resolveBackTarget()`, and `FuzzyScreenFingerprint` (Jaccard) are reused by the new classes.

---

## 2. Phases, files, and tests

Each phase ends with one focused commit, after `testDebugUnitTest` + `verifyNoTeachModeInRelease` (and the backend suite when touched).

### P1 — Finish the step contract (commit the existing work)
- Wire `RecipeAdapter.parseStepsJson` into `SaarthiAccessibilityService.startGuidance`, replacing `parseSteps()`. Carry `pre`, `action`, `expected_dialogs`, `timeouts`, `optional`, and plan `goal_post`.
- Call `fetchNavGraphSubset` once at session start (off the main thread, cached per package with an ETag). The session must work without it.
- Apply D2 (auth on graph-subset) and D4 (`app_version_range`).
- Confirm `plan_node` / `grounded_plan_node` validate against the v2 Pydantic model and never emit coordinates (a test already exists; extend it to the grounded path).
- **Tests:** existing `test_step_contract_v2.py`, `RecipeAdapterTest.kt`; add a graph-subset auth test.

### P1.5 — Guide-only hotfix (small, separate commit)
- Delete `performGlobalAction(GLOBAL_ACTION_BACK)` at `SaarthiAccessibilityService.kt:1727`. Until P7 lands, the "Go Back" chip highlights `resolveBackTarget()` and speaks "press Back".
- Add `scripts/check_guide_only.sh`, a grep gate for `performAction(`, `dispatchGesture(`, `performGlobalAction(` under `mobile/android/app/src/main`, and wire it into CI.
- Add Android `testDebugUnitTest` + `verifyNoTeachModeInRelease` to `.github/workflows/ci.yml`. CI does not run them today.

### P2 — Snapshot and signature scoring
- `ScreenSnapshot`, `SnapshotBuilder`, `SignatureScorer`, and `WindowKind` classification from `AccessibilityWindowInfo.type` plus structure (popup = small non-fullscreen app window; bottom sheet = bottom-anchored with scrim; dialog = `TYPE_APPLICATION` sub-window or centered modal).
- `activeAppRoots()` is extended to also expose `TYPE_SYSTEM` (nav bar) and `TYPE_INPUT_METHOD` windows to the snapshot, **classified, not merged** into app nodes.
- Weights and bands are read from `GuidanceConfig`.
- **Tests:** `SignatureScorerTest` covering dynamic chat list → MATCH, title-less screen, same title on two screens, ta/hi system language, `must_not_have` penalty, and package hard gate. `SnapshotBuilderTest` checks the toolbar is kept when there are >600 nodes.

### P3 — Event pipeline and settle detection
- Add `typeViewLongClicked|typeViewTextChanged` to `saarthi_accessibility.xml` and `onServiceConnected`.
- `SettleDetector`: hide the highlight in the same frame on `WINDOW_STATE_CHANGED`/scroll; settle at 350 ms quiet or 1,500 ms cap; `WAITING_LOADING` on a visible `ProgressBar` or recipe loading marker; slow prompt at 3,000 ms; serialized single-thread dispatcher. This replaces the 35/50 ms debounce for verdicts. The debounce stays only for cheap re-highlight on scroll.
- **Tests:** `SettleDetectorTest` with a fake clock (burst of content changes → one settle; spinner → no verdict, then slow prompt; cap fires under continuous churn).

### P4 — Click attribution
- `ClickAttributor` (resource_id + text, IoU ≥ 0.6, ancestor/descendant via snapshot parent ids). It replaces `matchesClick` as the *advance* trigger. **A click no longer advances the step on its own.** It only records evidence for the verifier. This fixes CURRENT_STATE bug #2.
- Text-changed: store `nonEmpty: Boolean` only. Never store text, and skip password/sensitive fields entirely.
- **Tests:** `ClickAttributorTest`.

### P5 — Position-on-path verifier + hysteresis
- `PathVerifier` implements the spec pseudo-code exactly. It returns `Verdict` ∈ {`ADVANCE`, `SKIP_AHEAD`, `REANCHOR`, `STILL_HERE`, `REROUTE`, `RECOVER_BACK`, `HOLD`, `UNEXPECTED_DIALOG`, `EXPECTED_DIALOG`, `OFF_APP`, `UNKNOWN_SCREEN`, `COMPLETED`, `REPLANNING`}.
- `HysteresisGate`, `LocalNavGraph`, recovery counter (slow mode at 3, restart offer at 5), and completion **only** on `goal_post`.
- Stop the per-update `SCREEN_CHANGED` upload for local plans (decision D3). The backend is called only on `REPLANNING`.
- `diagnoseWrongScreen()` is kept as a thin wrapper over `PathVerifier` for existing callers and tests.
- **Tests:** `PathVerifierTest` with one test per verdict branch.

### P6 — Edge-case behaviours (29 rows)
- Wire each verdict to its user-facing behaviour in `GuidanceSessionController`.
- Localized strings (en/ta/hi) go in `GuidedStrings`. TTS is not touched.
- **Tests:** replay scenarios (P11 harness, built early in P5) with ≥1 per row × 3 recipes where the row applies.

### P7 — Back navigation on every phone
- `NavModeDetector` and the 3-tier `resolveBackTarget()` (in-app Up → SystemUI Back node → gesture swipe hint). Popup/sheet: close control, else a "tap outside" scrim region.
- **Tests:** gesture vs three-button fixtures; grep gate stays green.

### P8 — Resolver upgrades + escalation ladder
- Clickable-ancestor promotion capped at ≤ 60% screen area (fixes bug #5), `context` tie-break, `ambiguity_gap = 0.08` → `confidence = LOW` (currently the result is unresolved with no highlight), and a viewport/toolbar/nav-bar clipping check → needs scroll.
- `EscalationLadder` with 6 rungs; scroll end detection via `ACTION_SCROLL_FORWARD/BACKWARD` availability in the node's action list (read only, never performed).
- **Tests:** extend `StepResolverLocaleTest` / `ShortlistTest`; add `EscalationLadderTest`.

### P9 — Highlight precision
- `HighlightGate` for the stale-highlight invariant; HIGH/LOW ring styles; 48 dp minimum; clip to visible; opposite-half card placement + IME avoidance (extend `CardPlacement`); scroll-hint, gesture-back, and tap-outside visuals; `reducedMotion`; debug calibration overlay.
- **Tests:** extend `Phase8UxAndGeometryTest` (cutout offset, minimum ring, card never overlaps target/IME, stale highlight never drawn).

### P10 — State machine as single source of truth
- `GuidanceStateMachine` replaces the boolean flags in the service. Redacted transition log. Map onto the **existing** Pigeon `SessionStateEnum` (no contract change, decision D1). Integrate pause/resume with the existing floating button.
- **Tests:** `GuidanceStateMachineTest` (legal/illegal transitions, log redaction).

### P11 — Replay harness, tooling, docs
- `src/test/.../replay/`: JSON fixture format, `FakeScreenSource`, `TestClock`, and `ReplayRunner`. The harness is built **early** (start of P5) so P5–P9 are tested through it.
- Debug-only `SnapshotRecorder` (applies `Redactor`), covered by extending `verifyNoTeachModeInRelease` to also forbid `ai.saarthi.debug.*` in release.
- Debug panel, privacy-safe metrics counters (step success, wrong→MATCH false-alarm proxy, time to recover, recoveries/session, ladder level), no-false-alarm suite.
- Docs: `ARCHITECTURE.md` (state machine + verifier), `DEVICE_TEST_CHECKLIST.md`.

---

## 3. Decisions needed before coding (public contracts)

| # | Contract | Proposal |
|---|---|---|
| **D1** | Pigeon | **No change.** Map engine states onto the existing `SessionStateEnum` (`GUIDING`, `VERIFYING`, `RECOVERING`, `PAUSED`, `DONE`, …). Fine-grained state goes only to logs and the debug panel. |
| **D2** | REST `GET /v1/nav/graph-subset` | It is public today: no auth dependency, mounted on the admin router. Proposal: require the **device JWT** (same as `/v1/sessions/*`) and move it to `/v1/sessions/{id}/nav-graph`, keeping the old path as a deprecated alias for one release. |
| **D3** | WebSocket / REST behaviour | Stop sending `SCREEN_CHANGED` on every screen update for local/recipe plans. Send only for `REPLANNING` (and keep live-agent mode unchanged). The wire schema is unchanged; send frequency drops sharply. |
| **D4** | Plan schema | Change `app_version_range` from string to `{ "min": str \| null, "max": str \| null }`. The adapter accepts the old `"*"` string. |
| **D5** | StepSpec field names | Keep wire names `target_spec` / `expected_after` (the adapter already also accepts `target` / `post`). Renaming would break every stored recipe and the KB seed for no behavioural gain. *(Deviation from spec wording.)* |
| **D6** | StepSpec additions | Add optional `disabled_hint: {en,ta,hi}` (row 17) and `loading_markers: [NodeMatcher]` (Phase 3). Add optional app-level `interstitials: [ScreenSpec]` (row 21). All are additive and default to empty. |

---

## 4. Risks

- **Service refactor regression.** Mitigation: move decision logic out first (pure classes plus tests), then switch the service over one event type at a time, with the existing 91 tests kept green.
- **Window-kind heuristics differ by OEM.** Mitigation: `AMBIGUOUS → HOLD` never shows the user anything; device checklist covers Samsung/Xiaomi/Oppo/Pixel.
- **Settle cap under endless animation** (shimmer, video). The cap forces evaluation at 1.5 s; hysteresis absorbs a single bad verdict.
- **Nav-graph coverage is thin for most apps.** The verifier degrades to `RECOVER_BACK`, which is today's behaviour minus the policy violation.
- **No device in CI.** The replay harness covers logic; overlay pixel accuracy still needs the manual checklist.

---

## 5. Additional improvements recommended (beyond the spec)

1. **Self-healing recipes.** When `TAP_TARGET` + `post` MISMATCH but the next step's target resolves (row 3), send a redacted *divergence* record to the existing KB review queue (kb-phase5). Recipes then fix themselves from real usage instead of failing silently.
2. **Recipe lint in CI.** Validate every recipe against the JSON Schema; require en/ta/hi for every step and `goal_post` on every plan; reject coordinates. This is cheap and catches the most common regressions.
3. **Confidence-aware speech.** On LOW confidence, speak the position cue *before* the label ("the three dots at the top right, called More options"). Elderly users find a location faster than a word.
4. **"Show me again" voice command** that replays the cursor flight to the current target. It needs only a `ControlGrammar` entry, no STT change.
5. **Per-OEM label packs.** Settings labels differ by OEM (Samsung "Connections" vs Pixel "Network & internet"). Key recipe label variants by `DeviceContext.oem` instead of growing one flat `text_any` list, which reduces ambiguous matches.
6. **Grace for slow users.** Scale `idle_1` / `idle_2` and the settle cap by slow mode and by the user's system "Time to take action" setting (`accessibility_interactive_ui_timeout_ms`) when set.
7. **Session resume after process death.** Persist `{plan_id, step index, recovery count}` so an Android kill of the service mid-guide resumes instead of restarting.
8. **Android CI parity.** CI does not currently run any Gradle task. Add an Ubuntu job for `testDebugUnitTest`, `verifyNoTeachModeInRelease`, and the guide-only grep gate.

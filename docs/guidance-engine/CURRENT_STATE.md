# Guidance Engine — Current State & Baseline Discovery

> Generated during **Phase 0** of Guidance Engine v2 (`docs/guidance-engine/CURRENT_STATE.md`).  
> Reflects verified inspection of the Kotlin Android client, FastAPI/LangGraph backend, recipes, schemas, and navigation graph.
>
> **Update 2026-11-30:** Baseline test results, the status of the partly-done Phase 1 work, and the proposed phase plan are in [`IMPLEMENTATION_PLAN.md`](IMPLEMENTATION_PLAN.md). One more finding since this file was written: `GET /v1/nav/graph-subset` has no auth dependency (see plan decision D2).
>
> **Status 2026-11-30 — Guidance Engine v2 implemented (P1–P11).** Sections 1–5 below describe the system *before* v2 and are kept for history. Current design: [`ARCHITECTURE.md`](ARCHITECTURE.md). Device QA: [`DEVICE_TEST_CHECKLIST.md`](DEVICE_TEST_CHECKLIST.md).
>
> | Phase | Where it lives | Status |
> |---|---|---|
> | P1 step contract (+D2, D4, D6) | `docs/schemas/*`, `scripts/gen_models.py`, `RecipeAdapter.kt`, `/v1/sessions/{id}/nav-graph` | Done |
> | P1.5 guide-only | `scripts/check_guide_only.sh`, CI `guide-only` + `android` jobs | Done; `performGlobalAction` removed |
> | P2 snapshot + scoring | `screen/ScreenSnapshot.kt`, `SnapshotBuilder.kt`, `SignatureScorer.kt`, `accessibility/AndroidSnapshotSource.kt` | Done (bugs #4, #5, #6, #7 fixed) |
> | P3 settle | `accessibility/SettleDetector.kt` + long-click/text-changed events | Done (bug #3 fixed) |
> | P4 click attribution | `resolve/ClickAttributor.kt` | Done (bug #2 fixed: clicks never advance on their own) |
> | P5 verifier | `resolve/PathVerifier.kt`, `HysteresisGate.kt`, `LocalNavGraph.kt`, `PostSpec.kt` | Done (bug #8 fixed: no per-update upload, D3) |
> | P6 edge cases | `session/GuidanceSessionController.kt`; `replay/EdgeCaseReplayTest.kt` (all 29 rows) | Done |
> | P7 back navigation | `resolve/BackNavigation.kt`, overlay swipe-back hint | Done (bug #1 fixed) |
> | P8 resolver + ladder | `StepResolver.resolveOnSnapshot`, `EscalationLadder.kt` | Done |
> | P9 highlight precision | `overlay/HighlightGate.kt`, `OverlayManager` (soft ring, opposite-half card, reducedMotion, debug calibration) | Done |
> | P10 state machine | `session/GuidanceStateMachine.kt` | Done; coarse state mapped to `SessionCoordinator` (see limitation below) |
> | P11 testing + tooling | `replay/` harness + JSON fixtures, debug `SnapshotRecorder` + panel, `GuidanceMetrics` | Done |
>
> **Known limitations:** (1) no Kotlin→Flutter status callback exists today (`onSessionStateChanged` is never invoked), so coarse states reach `SessionCoordinator` only; exposing them to Flutter needs a new bridge method (contract change, not made). (2) Metrics stay local (debug panel); sending them would need a new stream message type. (3) Voice control commands ("show me again", "repeat", "back", "stop") reach the overlay through the `handleVoiceCommand` bridge method from the chat input; they are not sent to the backend. (4) Nothing has been run on a physical device yet — see the checklist.

---

## 1. Current End-to-End Guidance Session Flow (`plan arrives → step resolved → highlight → event → verdict`)

1. **Plan Arrival & Launch (`Flutter` → `SaarthiHostApiImpl` → `SaarthiAccessibilityService`):**
   - `SaarthiBackendApi` (`mobile/lib/core/backend_api.dart`) sends user utterances to `POST /v1/sessions/{id}/events` (or matches offline via `LocalTaskMatcher`) and receives a `Plan` / directive payload.
   - Flutter invokes MethodChannel `ai.saarthi/host` (`startGuidance`), handled by `SaarthiHostApiImpl.kt`, which resolves a launcher/settings `Intent` (`resolveLaunchIntent` / `resolveSettingsIntent`), calls `SaarthiAccessibilityService.startGuidance(...)` (or starts `FloatingOverlayService`), and opens the target app via `context.startActivity(...)`.

2. **Session Initialization (`SaarthiAccessibilityService.startGuidance`):**
   - Parses `stepsJson` into `List<GuidanceStepNavigator.StepSpec>` (containing `stepId`, `caption`, `speechText`, `labels`, `viewIdHints`, `roles`, `regionHint`, `expectedPackage`, `expectedAfter`).
   - Initializes `StepEngine`, `SessionCoordinator`, `SessionStreamClient` (WebSocket `/v1/sessions/{id}/stream`), and `PlanAheadExecutor` (when `liveAgentMode == false`).
   - Renders `StepCardView` immediately, speaks step 1 via `TtsSpeaker`, sets an `AUTO_LAUNCH_GRACE_MS = 650L` grace window, and runs `updateOverlayFromLiveTree(allowSkipAhead = true)` plus follow-up scans at `110ms` and `280ms`.

3. **Tree Collection & Snapshot Building (`activeAppRoots` → `collectNodes` → `ScreenNormalizer`):**
   - `activeAppRoots()` filters `windows` for `AccessibilityWindowInfo.TYPE_APPLICATION` where `packageName != "ai.saarthi"`, sorted descending by `layer`, plus `rootInActiveWindow`.
   - `collectNodes()` performs a DFS traversal capped at `MAX_SCAN_NODES = 600` (`SaarthiAccessibilityService.kt:2049`), splitting nodes into visible (`outNodes`) and off-screen (`offscreenNodes`) buckets. If `rawNodes.size > 60` (`ScreenNormalizer.MAX_ELEMENTS`), a priority sort keeps up to 60 elements (step candidates > top-bar interactive > interactive > top-bar > others).
   - `ScreenNormalizer.buildLocalFastSnapshot()` produces an in-memory snapshot without running PII regexes or SHA-256 hashing (`< 5 ms` matching), while `ScreenNormalizer.normalizeAndRedact()` runs on `Dispatchers.Default` to redact PII (`Redactor.kt`) and compute `ScreenSignature` (SHA-256 of `package|windowClass|top-20 canonical labels`).

4. **Target Resolution (`StepResolver.kt`):**
   - `StepResolver.resolve(TargetSpecDto, RedactedSnapshot)` scores visible nodes across labels (`0.48` exact, `0.45` separator-stripped, `0.38` word-prefix / `tokenRatio >= 0.85` / Levenshtein `>= 0.85`, `0.35` word boundary `\b...\b`), actionable `viewId` hint (`+0.25`), `role` (`+0.10`), `regionHint` (`+0.10`), and `isActionable` (`+0.10`).
   - Resolves when `best.score >= 0.55f` and no non-overlapping rival is within `0.15f`.
   - When `regionHint == "top_right"` fails normal matching, `fallbackOverflowMatch()` calls `GuidanceStepNavigator.resolveTopRightOverflowFallback()`.

5. **Visual Highlighting (`OverlayManager.kt`):**
   - Draws strictly two `TYPE_ACCESSIBILITY_OVERLAY` windows:
     1. `HighlightCanvasView` (`FLAG_NOT_TOUCHABLE`): scrim, 4dp pulsing gold ring (padded to min `48dp`), Bezier flying cursor + comet trail, tether line, or off-screen scroll arrow.
     2. `StepCardView` (`FLAG_NOT_FOCUSABLE`, touchable): step caption, notice banner, action chips, voice waveform, `Repeat` / `Back` / `Next` / `Stop` buttons, placed via `CardPlacement.computeBannerPlacement` avoiding the target and IME.

6. **Event Handling, Advancement & Recovery:**
   - `onAccessibilityEvent()` subscribes to `TYPE_WINDOW_STATE_CHANGED`, `TYPE_WINDOWS_CHANGED`, `TYPE_WINDOW_CONTENT_CHANGED`, `TYPE_VIEW_SCROLLED`, and `TYPE_VIEW_CLICKED`.
   - **Click events (`handleViewClicked`):** Calls `GuidanceStepNavigator.matchesClick()` (labels, viewId hints, or bounds intersecting target bounds ± `24dp`). If matched, triggers `onTargetTappedSuccess()` (`SUCCESS_TICK_MS = 130L`) and **advances `currentStep` unconditionally** before the target screen's postcondition is verified. If unmatched on a clickable/labeled node, sets `recoveryNotice` ("wrong tap") and speaks immediately.
   - **Window/Content events:** `EventDebouncer` processes `TYPE_WINDOW_STATE_CHANGED` immediately on package/windowClass change (`clearHighlightInstant()`) and schedules a `35ms`/`50ms` trailing scan (`DEBOUNCE_REANCHOR_MS = 35L`, `TRAILING_REANCHOR_MS = 50L`). `updateOverlayFromLiveTree()` checks `evaluateStepCompletion()`, resolves current step, or checks `findSkipAheadIndex()` (`+1..+3` steps).
   - **Missing target:** After `MISSING_TARGET_RECOVERY_MS = 1200L`, `triggerTargetMissingRecovery()` runs `GuidanceStepNavigator.diagnoseWrongScreen()` (`LeftTargetApp`, `UnexpectedDialog`, `BacktrackedToStep`, `WrongSubScreen`, `OnTrack`) and asynchronously posts `POST /v1/sessions/{id}/recover` to backend `recover_node`.

---

## 2. Spec Gap Analysis: Exists vs. Partial vs. Missing

| Phase / Area | Exists Today | Partial | Missing vs. Guidance Engine v2 Spec |
|---|---|---|---|
| **Central Config** | Scattered constants in `SaarthiAccessibilityService`, `StepResolver`, `OverlayManager`, `config.py` | — | Single `GuidanceConfig.kt` & backend `guidance_config.py` with all weights, thresholds, timeouts, and `reducedMotion` |
| **Phase 1: Step Contract** | `scripts/gen_models.py`, `Plan`, `StepSpec`, `TargetSpec`, `Postcondition` (`AnyOfLabels`, `ElementState`, `RowSubtitle`, `PackageOnly`), recipes (`font_size_v2.json`, `display_font_size_v1.json`) | `StepSpec` has `target_spec`, `expected_after`, `instructions_by_lang`, `expected_after_signature` | `GuidancePlan` (`app_version_range`, `goal_post`, `nav_graph_ref`); `StepSpec` (`pre: ScreenSpec`, `action`, `expected_dialogs`, `timeouts`, `optional`); `ScreenSpec` (`window_kind`, `title_any`, `must_have`, `must_not_have`, `fingerprint`, `min_score`); `NodeMatcher`; `TargetSpec` (`position_prior`, `context`, `scroll_hint`); `Postcondition` (`SCREEN`, `IN_PLACE`, `DIALOG`, `TEXT_ENTERED`, `ANY_OF`); legacy recipe adapter; migrated 3-lang recipes (incl. Settings Wi-Fi); nav-graph subset endpoint |
| **Phase 2: Screen Snapshot & Signature Scoring** | `ScreenNormalizer`, `ScreenSignature` (SHA-256), `FuzzyScreenFingerprint` (Jaccard over `role|viewId|className`) | Top-bar heuristic in 60-element cap | Dedicated on-device `ScreenSnapshot` capturing windows (`WindowKind`), title/toolbar preservation immune to the 600-node cap, and `SignatureScorer.score(spec, snap)` with weighted components and `MATCH`/`AMBIGUOUS`/`MISMATCH` bands + breakdown |
| **Phase 3: Event Pipeline & Settle Detection** | `EventDebouncer`, `clearHighlightInstant` on window change | `35ms`/`50ms` debounce evaluates mid-transition; does not hide highlight immediately on scroll | `typeViewLongClicked`, `typeViewTextChanged`; `SettleDetector` (`350ms` quiet / `1500ms` cap); `ProgressBar`/loading detection (`WAITING_LOADING` + `3000ms` slow prompt); serialized coroutine emission |
| **Phase 4: Click Attribution** | `handleViewClicked` + `GuidanceStepNavigator.matchesClick` | Unconditionally advances step on click without awaiting settled postcondition | `ClickAttributor.kt` (`TAP_TARGET` via resource_id+text, bounds IoU ≥ 0.6, ancestor/descendant; `TAP_OTHER`; `NONE` with timestamp & snapshotId); `TYPE_VIEW_TEXT_CHANGED` non-empty tracking; `TYPE_VIEW_SCROLLED` direction tracking |
| **Phase 5 & 6: Verification & Edge Cases** | `evaluateStepCompletion`, `findSkipAheadIndex`, `findBacktrackIndex`, `diagnoseWrongScreen` | Missing-target timer runs after 1200ms; wrong-screen uses top-bar header string + backend `/recover` | Full on-device `onSettled(snap)` position-on-path verification (`pre`/`post`/`goal_post`), 2-settle hysteresis, local `NavGraph` forward `REROUTE` vs `RECOVER_BACK`, recovery counter (slow mode at 3, restart offer at 5), 4s off-app grace pause + floating button "Continue guide?", scroll overshoot reversal, disabled target explanation, 10s/25s idle stages, strict `goal_post` completion |
| **Phase 7: Universal Back Navigation** | `StepResolver.resolveBackTarget()` (in-app top-left Back/Up) | `SaarthiAccessibilityService.kt:1727` calls `performGlobalAction(GLOBAL_ACTION_BACK)` (**policy violation**) | `NavModeDetector` (`navigation_mode` 0/1/2 + SystemUI fallback); 3-tier `resolveBackTarget` (in-app Up → SystemUI nav-bar Back → animated gesture left-edge swipe hint); popup "tap outside" scrim highlight; complete removal of `performGlobalAction` + CI lint check |
| **Phase 8: Target Resolution & Escalation** | 8-tier scoring, `resolveTopRightOverflowFallback`, basic `clickableAncestorId` | Ambiguity gap `0.15f` returns `AMBIGUOUS` (no highlight); ancestor promotion lacks `<= 60%` area bound | `<= 60%` screen area cap on clickable-ancestor promotion; `TargetSpec.context` tie-breaker; `ambiguity_gap = 0.08f` with `confidence = LOW`; viewport/toolbar/navbar clipping check; 6-step `EscalationLadder` |
| **Phase 9: Highlight Precision** | `OverlayManager`, `CardPlacement` (origin mapping, cutouts, IME avoidance, 48dp min size) | No `snapshot_id` guard on draw; no low-confidence visual ring; no reducedMotion config flag | Strict `highlight.snapshotId == latestSettledSnapshot.id` invariant; `HIGH` vs `LOW` ring style; 1-frame hide on transition/scroll; scroll-hint, gesture-back, and tap-outside visuals; `GuidanceConfig.reducedMotion`; opposite-half card placement rule |
| **Phase 10: State Machine** | `SessionCoordinator.State` enum (13 states) | Mixed into `SaarthiAccessibilityService` boolean flags (`isTransitioningStep`, `preparingActive`, etc.) | Single source of truth sealed-class `GuidanceStateMachine` (all 21 states), redacted transition logs, Pigeon status updates, floating button pause/resume |
| **Phase 11: Testing & Tooling** | Unit tests for `StepResolver`, `GuidanceStepNavigator`, `PostconditionEvaluator`, `CardPlacement`, `Redactor` | — | Replay harness (`FakeScreenSource`, deterministic clock, JSON fixtures), debug-only `SnapshotRecorder` stripped in release, 29 Phase-6 edge-case tests across 3 migrated recipes, dynamic-content no-false-alarm tests, debug panel, privacy-safe metrics, `DEVICE_TEST_CHECKLIST.md`, `ARCHITECTURE.md` |

---

## 3. Where Verification Currently Happens (Device vs. Backend `verify_node`)

- **On-device verification (partial & inconsistent):**
  - `SaarthiAccessibilityService.handleViewClicked()` declares step success immediately upon `TYPE_VIEW_CLICKED` matching the target (`onTargetTappedSuccess()`), **bypassing postcondition checks** on the next screen.
  - `GuidanceStepNavigator.evaluateStepCompletion()` evaluates `PostconditionEvaluator.evaluate()` when `updateOverlayFromLiveTree()` fires, and `PlanAheadExecutor.onScreenUpdated()` checks `expectedAfterSignature` / `expectedPackage`.
- **Backend verification & recovery (every screen update):**
  - `SaarthiAccessibilityService.updateOverlayFromLiveTree()` (`lines 1303–1355`) launches a background coroutine on every screen update to send `SCREEN_CHANGED` (via WebSocket `SessionStreamClient.sendScreenUpdate` or HTTP `BackendClient.sendEvent`), triggering backend `verify_node` (`backend/app/agent/nodes/verify.py`).
  - On missing target (`1200ms`), `triggerTargetMissingRecovery()` (`lines 1745–1779`) unconditionally issues `POST /v1/sessions/{id}/recover`, invoking backend `recover_node` (`backend/app/agent/nodes/recover.py`).
  - Moving verification strictly on-device will eliminate per-tap network latency, support offline/poor-network reliability, and restrict backend calls exclusively to genuine `REPLANNING`.

---

## 4. Enabled Accessibility Event Types and Service Flags

Observed in `mobile/android/app/src/main/res/xml/saarthi_accessibility.xml` and `SaarthiAccessibilityService.onServiceConnected()` (`lines 241–253`):

- **Currently Enabled `eventTypes`:**
  - `TYPE_WINDOW_STATE_CHANGED`
  - `TYPE_WINDOW_CONTENT_CHANGED`
  - `TYPE_WINDOWS_CHANGED`
  - `TYPE_VIEW_SCROLLED`
  - `TYPE_VIEW_CLICKED`
- **Missing `eventTypes` (Needed for Phase 3/4):**
  - `TYPE_VIEW_LONG_CLICKED` (`typeViewLongClicked`)
  - `TYPE_VIEW_TEXT_CHANGED` (`typeViewTextChanged`)
- **Currently Enabled `flags`:**
  - `FLAG_INCLUDE_NOT_IMPORTANT_VIEWS`
  - `FLAG_REPORT_VIEW_IDS`
  - `FLAG_RETRIEVE_INTERACTIVE_WINDOWS`
  - `FLAG_REQUEST_ENHANCED_WEB_ACCESSIBILITY`
- **Capabilities:** `canRetrieveWindowContent="true"`, `canTakeScreenshot="true"`, `notificationTimeout="16"`.

---

## 5. Known Bugs and Risks Noticed During Inspection

1. **[CRITICAL POLICY VIOLATION] `performGlobalAction(GLOBAL_ACTION_BACK)` Used in Recovery (`SaarthiAccessibilityService.kt:1727`):**
   - Under `WrongScreenDiagnosis.WrongSubScreen`, tapping the `[← Go Back]` chip executes `performGlobalAction(GLOBAL_ACTION_BACK)`. This violates Guide-Only Invariant #1 and fails on-device guide-only compliance. Must be removed and replaced by highlighting in-app Up / SystemUI 3-button Back / gesture left-edge swipe hint.
2. **Premature Advance Before Settle (`SaarthiAccessibilityService.kt:801-805, 831-866`):**
   - Tapping the target advances `currentStep` after `130 ms` without waiting for the UI transition to settle or checking the step's `post` condition. Slow loads, unexpected dialogs, or missed navigations silently advance into the wrong step or trigger false completion.
3. **Mid-Transition Evaluation Loops (`DEBOUNCE_REANCHOR_MS = 35L`, `TRAILING_REANCHOR_MS = 50L`):**
   - Re-evaluating 35–50 ms after content changes causes `StepResolver` and `diagnoseWrongScreen()` to inspect half-rendered animated transitions and transient empty states.
4. **600-Node DFS Cutoff Drops Toolbar/Title Nodes (`SaarthiAccessibilityService.kt:2049`):**
   - `collectNodes()` aborts DFS as soon as `outNodes.size >= 600`. On screens with deep recycler lists preceding toolbar wrappers in tree order, title/toolbar elements may never be reached.
5. **Unconstrained Clickable-Ancestor Promotion (`SaarthiAccessibilityService.kt:2056, 2072`):**
   - `collectNodes()` inherits `clickableAncestorRect` onto non-clickable child nodes without checking whether the ancestor covers `> 60%` of the screen (which can highlight full-screen containers instead of compact controls).
6. **Window Root Filtering Excludes System & Popup Classification (`SaarthiAccessibilityService.kt:937-953`):**
   - `activeAppRoots()` filters exclusively for `TYPE_APPLICATION`, omitting `TYPE_SYSTEM` (needed to locate SystemUI 3-button nav bar Back nodes and system dialogs) and failing to classify `DIALOG`, `POPUP_MENU`, and `BOTTOM_SHEET` window kinds.
7. **`AccessibilityNodeInfo` Recycling on API < 33:**
   - Child and root `AccessibilityNodeInfo` objects obtained via `getChild()` / `windows` are not explicitly recycled on API levels `< 33` (`Build.VERSION_CODES.TIRAMISU`).
8. **Continuous Background Network Transmission During Local Plans (`SaarthiAccessibilityService.kt:1303-1355`):**
   - Even when executing a local plan, `updateOverlayFromLiveTree()` launches redaction and emits `SCREEN_CHANGED` on every update, risking server-side directives overriding local step state.

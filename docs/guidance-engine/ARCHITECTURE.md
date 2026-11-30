# Guidance Engine v2 — Architecture (State Machine & Verification)

> Companion to [CURRENT_STATE.md](CURRENT_STATE.md) and [DEVICE_TEST_CHECKLIST.md](DEVICE_TEST_CHECKLIST.md).

---

## 1. Design Principle: Guide-Only, On-Device Verification

Saarthi highlights controls and speaks localized instructions (**English, Tamil, Hindi**); the **user performs every tap**. Production Android code never calls `performAction(...)`, `dispatchGesture(...)`, or `performGlobalAction(...)` against third-party apps (enforced by `scripts/check_guide_only.sh` and CI).

For local/recipe plans, all screen scoring, click attribution, position-on-path verification, hysteresis, and local nav-graph rerouting execute **on-device in pure Kotlin**. The backend is called only when the user is genuinely off-map (`REPLANNING`) using a PII-redacted `RedactedSnapshot` (`Redactor.kt`).

---

## 2. Architecture Flow & State Machine

```
AccessibilityEvent ─► SaarthiAccessibilityService ─► SettleDetector (350ms quiet / 1500ms cap)
                         │ click/long/text/scroll               │ onSettled
                         ▼                                      ▼
                   ClickAttributor                   AndroidSnapshotSource → ScreenSnapshot
                         │                                      │
                         └──────────► PathVerifier.verify(...) ◄┘
                                              │ Verdict
                                        HysteresisGate (2 settles or wrong-tap backed)
                                              │
                                              ▼
                                   GuidanceSessionController
                                    ├── GuidanceStateMachine (single source of truth)
                                    ├── GuidanceMetrics (privacy-safe session counters)
                                    └── Effects → OverlayManager / TtsSpeaker / Backend REPLANNING
```

### Sealed State Machine (`GuidanceStateMachine.kt`)

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> LAUNCHING: start()
    LAUNCHING --> LOCATING: start()
    LOCATING --> GUIDING: target_found
    LOCATING --> SCROLL_HINT: ladder_scroll
    LOCATING --> NOT_FOUND: target_missing
    NOT_FOUND --> ESCALATING: ladder_next
    GUIDING --> SETTLING: onEventActivity
    SCROLL_HINT --> SETTLING: onEventActivity
    SETTLING --> WAITING_LOADING: ProgressBar / loading marker
    WAITING_LOADING --> SETTLING: event
    WAITING_LOADING --> VERIFYING: settled
    SETTLING --> VERIFYING: settled
    VERIFYING --> GUIDING: Advance / SkipAhead / Reanchor / StillHere
    VERIFYING --> REROUTE: local nav_graph forward route
    VERIFYING --> RECOVER_BACK: wrong sub-screen / unknown screen
    VERIFYING --> DIALOG_HANDLING: expected or unexpected dialog
    VERIFYING --> HOLD: ambiguous signature / hysteresis / interstitial
    VERIFYING --> PAUSED_OFF_APP: off-app > 4000ms grace
    VERIFYING --> REPLANNING: off-map replan needed
    VERIFYING --> COMPLETED: goal_post MATCH verified
    GUIDING --> ABORTED: user_stop
```

All transitions log only sanitized code tokens, step index, top-3 scores, and click attribution kind (`TAP_TARGET`, `TAP_OTHER`, `NONE`) — never screen text. Coarse states map to the existing Pigeon `SessionStateEnum` (`GuidanceState.toCoordinatorState()`).

---

## 3. On-Device Verification Algorithm (`PathVerifier.kt`)

On each settled `ScreenSnapshot`:

1. **Package Gate:** If `snap.packageName` is outside `allowedPackages` (target package + step `pre` packages + resolved launcher packages), return `OffApp(snap.packageName)`. After `OFF_APP_GRACE_MS = 4000ms`, the controller enters `PAUSED_OFF_APP`, hides overlays, and shows `"Continue guide?"` on the floating button.
2. **Dialog / Popup Classification:** If top window is `DIALOG`, `POPUP_MENU`, or `BOTTOM_SHEET`, score against `step[i].expectedDialogs`. Match → `ExpectedDialog`; mismatch → `UnexpectedDialog` (spotlights dismiss/cancel control via `resolveDialogDismissTarget()` or `"tap outside"` region via `BackNavigation`).
3. **Completion Check:** Evaluate `plan.goalPost` via `PostSpec.matches(snap, postContext)`. Return `Completed` **only** when `goalPost` matches (never on last tap alone).
4. **In-Place & Postcondition Step Advance:**
   - If `click == TAP_TARGET` and `step[i].post` holds → `Advance(i + 1)`.
   - If `step[i].post` is `IN_PLACE` or `TEXT_ENTERED` and matches → `Advance(i + 1)`.
   - If `click == TAP_TARGET` and `step[i].post` mismatches, check if `step[i + 1].pre` matches → `Advance(i + 1, divergent = true)` (row 3 divergence) else `Replanning`.
5. **Position-on-Path Matching (`argmax_j`):** Score `step[j].pre` across all steps using `SignatureScorer.score()` (package hard gate + weighted `window_kind`, `title`, `must_have`, `must_not_have` penalty, structural Jaccard `fingerprint`, and weak `activity_hint`; `MATCH >= 0.75`, `AMBIGUOUS 0.50–0.75`).
   - Best `MATCH` at `j > i` → `SkipAhead(j)` (only across non-irreversible steps).
   - Best `MATCH` at `j < i` → `Reanchor(j)`.
   - Best `MATCH` at `j == i` → `StillHere(click)` (speaks `"different button"` / `"different switch"` if `click == TAP_OTHER`).
6. **Local Nav Graph Rerouting (`LocalNavGraph.kt`):** If no step `pre` matches confidently and `navGraph.locate(snap)` finds node `n`: compute BFS shortest forward path to `step[i].pre`. If forward route length ≤ back distance → `Reroute(edges)`; else `RecoverBack`.
7. **Ambiguous / Unknown Fallback:** `AMBIGUOUS` → `Hold` (re-evaluate next frame); otherwise `UnknownScreen` → `RecoverBack` (up to `MAX_BACK_RECOVERY_ATTEMPTS`, then `Replanning`).

### Hysteresis & Recovery Escalation
- **Hysteresis (`HysteresisGate.kt`):** Correct verdicts (`Advance`, `SkipAhead`, `Reanchor`, `Completed`) apply immediately on the first settle. Wrong verdicts require **2 consecutive identical settles**, or **1 settle backed by `TAP_OTHER`**.
- **Recovery Counter:** At `3` recoveries → `EnterSlowMode` (shorter prompts, stretched idle timers `1.5x`). At `5` recoveries → `OfferRestart` (relaunch app + re-anchor at step 0).

---

## 4. Settle Detection, Resolution & Highlight Invariants

- **Settle (`SettleDetector.kt`):** Same-frame highlight hide on `WINDOW_STATE_CHANGED`, `WINDOWS_CHANGED`, or `VIEW_SCROLLED`. Emits `Settled` after `350 ms` quiet or `1500 ms` hard cap. Visible `ProgressBar` or `loading_markers` hold in `WAITING_LOADING` and emit `"please wait"` once after `slow_ms = 3000`.
- **Target Resolution (`StepResolver.resolveOnSnapshot`):** Preserves 8-tier scoring; caps clickable-ancestor promotion at `<= 60%` screen area; tie-breaks via `TargetSpec.context` (`ancestorResourceId`, `ancestorClass`, `siblingTextAny`) and `positionPrior`; uses `LOW` confidence (soft ring + localized spoken position cue) when top-2 gap `< 0.08`; detects viewport/toolbar/nav-bar clipping (`isClipped`) to show scroll hint.
- **Not-Found Ladder (`EscalationLadder.kt`):** `RESETTLE` → `SCROLL_HINT` (reverses on `ACTION_SCROLL_FORWARD`/`BACKWARD` exhaustion or overshoot) → `OVERFLOW_MENU` → `REPLAN` → `VISION` (opt-in, non-sensitive only) → `HONEST_FAILURE` + relaunch.
- **Universal Back (`BackNavigation.kt`):** Priority: 1) in-app Up/Back arrow, 2) SystemUI nav-bar Back node (`3-button`/`2-button` mode), 3) animated left-edge swipe hint (`gesture` mode). Popups/sheets highlight close control or outside scrim region.
- **Stale-Highlight Invariant (`HighlightGate.kt`):** `HighlightGate.canDraw(highlightSnapshotId, latestSettledSnapshotId)` enforces highlights only draw for the current settled snapshot, mapped by subtracting `getLocationOnScreen()` overlay origin, padded to ≥ `48 dp`, clipped to safe bounds, with the step card placed on the opposite half from target and above the IME.

---

## 5. Utterance Trace & Literal Intent Fidelity (Part B0)

End-to-end path of a typed or spoken utterance (`en` / `ta` / `hi` / Tanglish / Hinglish):

```
ChatScreen._sendMessage (mobile/lib/features/conversation/chat_screen.dart)
  │
  ├─► [1] Active-guide voice control intercept
  │       SaarthiBridge.handleVoiceCommand -> SaarthiAccessibilityService.handleVoiceControlCommand
  │       -> ControlGrammar.match(transcript)   (ControlGrammar.kt)
  │
  └─► SaarthiBackendApi.sendUtterance (mobile/lib/core/backend_api.dart)
        │
        ├─► Online: POST /v1/sessions/{id}/events -> LangGraph create_graph() (backend/app/agent/graph.py)
        │     ├─► safety_node / is_refused_intent (unsupported sensitive check)
        │     ├─► intent_node (backend/app/agent/nodes/intent.py)
        │     │     ├─► [2] match_quick_reply()
        │     │     ├─► [3] prematched_app / installed app match
        │     │     ├─► [4] Groq structured intent classifier + intent_fidelity validator
        │     │     └─► clarify_node / answer_node (non-task -> SPEAK / ASK)
        │     └─► plan_node (backend/app/agent/nodes/plan.py)
        │           ├─► [5] _app_to_package (app name -> Android package)
        │           ├─► [6] Layer 1 _resolve_device_shortcut -> Layer 2 search_task_memory & plan_from_nav_kb
        │           └─► [7] Layer 3 subtask_graph / get_quick_settings_tile_hints / find_recipe / LLM plan
        │
        ├─► Response parsing: parseEventResponse (backend_api.dart)
        │     └─► [8] SPEAK / ASK vs high_level_plan vs app auto-launch fallback
        │
        └─► Offline / fallback: _offlinePlanWithPacks -> LocalTaskMatcher.match (LocalTaskMatcher.kt) -> _dynamicOfflineFallback
```

### Silent-Default & Override Points Eliminated
1. `ControlGrammar.kt`: previously matched <= 4-word utterances with 0.85 token overlap (`"ok"`, `"no"`) without verifying absence of task/app nouns or active guide context.
2. `backend_api.dart` (`inferAppPackage`): previously checked `"whatsapp"` / `"youtube"` before `"whatsapp business"` / `"youtube music"`, misrouting look-alike apps.
3. `backend_api.dart` (`parseEventResponse`): previously fell through on `SPEAK` / unknown intents to auto-launch an inferred app package.
4. `backend_api.dart` (`_offlinePlanWithPacks`, `_dynamicOfflineFallback`): previously auto-opened apps or matched offline packs for questions, chitchat, or opposite directions.
5. `backend/app/agent/nodes/intent.py`: previously ran `match_quick_reply` when idle (no active guide or confirmation) and blindly forced `how_to_question`/`out_of_scope` into `task` whenever an app or setting name appeared (`"Is WhatsApp safe?"` became a task).
6. `backend/app/agent/nodes/plan.py` (`_app_to_package`, `plan_node`): previously matched `"whatsapp"` / `"youtube"` greedily before `"whatsapp business"` / `"youtube music"`, and accepted Layer 1 shortcuts, Layer 2 memory/KB hits, Quick Settings tile hints, and recipes without validating literal direction (`on` vs `off`, `increase` vs `decrease`), setting, or package compatibility.
7. `LocalTaskMatcher.kt`: previously ranked offline packs by pure lexical + embedding similarity without rejecting opposite toggle/scale directions or question utterances.

# Guidance Engine v2 — Physical Device Test Checklist

Manual QA checklist for verifying Guidance Engine v2 across OEMs, navigation modes, accessibility display scales, and languages.

---

## 1. Device & Configuration Matrix

Run the core scenarios across at least one device per OEM row:

| OEM / Device | Navigation Mode | Font Scale | Theme | System Languages Tested |
|---|---|---|---|---|
| **Samsung** (One UI) | Gesture & 3-Button | Largest (Max) | Light & Dark | `en`, `ta`, `hi` |
| **Xiaomi** (MIUI / HyperOS) | Gesture & 3-Button | Largest (Max) | Dark | `en`, `hi` |
| **Oppo / Vivo / Realme** (ColorOS / Funtouch) | Gesture | Default & Max | Light | `en`, `ta` |
| **Google Pixel** (AOSP / Android 14–16) | Gesture & 3-Button | Largest (Max) | Light & Dark | `en`, `ta`, `hi` |

---

## 2. Debug Tooling Commands (Debug Builds Only)

Enable the on-screen diagnostic panel (state, step index, top-3 signature scores with breakdown, last click attribution, last verdict, privacy-safe `GuidanceMetrics`, plus cyan raw target bounds calibration rect):

```bash
# Show on-screen debug panel & calibration bounds overlay
adb shell am broadcast -a ai.saarthi.debug.GUIDANCE_PANEL_ON

# Hide debug panel
adb shell am broadcast -a ai.saarthi.debug.GUIDANCE_PANEL_OFF

# Capture current settled screen as a redacted JSON replay fixture (writes to files/replay/<name>.json)
adb shell am broadcast -a ai.saarthi.debug.SNAPSHOT_RECORD --es name samsung_wa_chats
adb shell run-as ai.saarthi cat files/replay/samsung_wa_chats.json

# Watch overlay coordinate calibration offset logs (cutout / status bar / notched screens)
adb logcat -s SaarthiOverlayCalib SaarthiGuidanceV2
```

---

## 3. Functional Scenarios (3 Migrated Recipes: WhatsApp Font Size, Settings Font Size, Settings Wi-Fi)

### Core Flow & Settle Behaviour
- [ ] **Happy path (`en`, `ta`, `hi`):** Guide starts cleanly, highlights each target on the settled frame, speaks single-language instruction, completes **only** when `goal_post` is reached (not on final tap before change).
- [ ] **Mid-transition hide:** Scrolling or changing screens immediately hides the highlight within 1 frame; no ghost ring lingers over new screen content.
- [ ] **Dynamic content stability:** Incoming WhatsApp message / clock tick / badge count update does **not** trigger `RecoverBack` or false wrong-screen notices (`false_alarm_proxy == 0`).
- [ ] **Loading spinner / slow app:** Visible `ProgressBar` holds in `WAITING_LOADING`; past `3s` speaks `"please wait, it's loading"`; advances once loaded.

### Wrong Path, Back Navigation & Dialogs
- [ ] **Tap wrong button (same screen):** Speaks `"That's a different button"` / `"different switch"` without moving step index.
- [ ] **Wrong sub-screen (3-Button nav):** Highlights in-app Up arrow if visible; otherwise highlights SystemUI nav bar Back button. Never presses Back autonomously.
- [ ] **Wrong sub-screen (Gesture nav):** Displays animated left-edge swipe hint + spoken swipe instruction.
- [ ] **Popup / Bottom sheet:** If explicit Cancel/Not now/✕ exists, highlights it; otherwise highlights outside scrim (`"Tap outside this box"`).
- [ ] **Back too far / Fast skip-ahead:** Pressing Back to an earlier step silently re-anchors; tapping two steps quickly skips ahead without error.
- [ ] **Leave app (`HOME` / Recents):** After `4s` grace period, overlays hide and floating orb prompts `"Continue guide?"`; tapping it returns to target app and re-anchors.

### Precision, Cutouts, Scrolling & Accessibility
- [ ] **Display cutout & notch offset:** Inspect `SaarthiOverlayCalib` cyan calibration rect vs gold spotlight box on camera-cutout phones in portrait and landscape; both align accurately on target control.
- [ ] **Large container safety:** Non-clickable labels inside large rows/cards do **not** highlight a container > 60% of the screen.
- [ ] **Small icon padding & viewport clip:** Tiny icons get at least a `48 dp` spotlight box; items clipped under the toolbar/nav bar trigger scroll hint instead of sliver highlight.
- [ ] **Card vs Target & IME collision:** StepCard defaults to the bottom safe area, flips to top only when the target is in the bottom card region, and stays above the soft keyboard when IME opens.
- [ ] **Scroll overshoot:** Scrolling past the target reverses scroll hint (`"Scroll back up a little"`).
- [ ] **Repeated wrong turns & idle:** Recovery #3 enters slow mode; Recovery #5 offers `"Start over"`; 10s idle re-speaks + bigger pulse; 25s idle offers `"Explain again?"`.
- [ ] **Sensitive screen invariant:** Navigating to UPI PIN / password screen immediately retracts overlays (`SENSITIVE_HOLD`) and leaves no snapshot on backend.
- [ ] **Reduced motion (`Settings → Remove animations`):** Cursor flight animation and comet trail are suppressed while static spotlight ring still renders.

### Literal Intent Fidelity (`en`, `ta`, `hi` + Romanized)
- [ ] **Informational questions:** `"Is WhatsApp safe?"` / `"WhatsApp பாதுகாப்பானதா?"` / `"क्या WhatsApp सुरक्षित है?"` answers verbally in chat without auto-launching WhatsApp or showing step overlays.
- [ ] **Opposite directions:** `"Turn off Wi-Fi"` / `"Decrease WhatsApp font size"` never launches turn-on / increase recipes.
- [ ] **Look-alike apps:** `"Open WhatsApp Business"` launches `com.whatsapp.w4b`; `"Open YouTube Music"` launches `com.google.android.apps.youtube.music`.
- [ ] **Bare app / ambiguous utterances:** `"WhatsApp"` or `"change the setting"` asks for clarification instead of launching a default flow.

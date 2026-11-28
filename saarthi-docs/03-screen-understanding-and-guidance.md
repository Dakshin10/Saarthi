# 03 — Screen Understanding and Visual Guidance

## 1. AccessibilityService configuration

`res/xml/saarthi_accessibility.xml`

```xml
<accessibility-service
    xmlns:android="http://schemas.android.com/apk/res/android"
    android:description="@string/a11y_description"
    android:accessibilityEventTypes="typeWindowStateChanged|typeWindowContentChanged|typeViewScrolled|typeWindowsChanged|typeViewClicked"
    android:accessibilityFeedbackType="feedbackGeneric"
    android:accessibilityFlags="flagReportViewIds|flagRetrieveInteractiveWindows|flagIncludeNotImportantViews"
    android:canRetrieveWindowContent="true"
    android:canTakeScreenshot="true"
    android:notificationTimeout="100"
    android:settingsActivity="ai.saarthi.SettingsActivity" />
```

- **Dormant by default.** The service stays connected but ignores events unless a guidance session is active. Outside a session it reads nothing.
- **Package allow-list in code** (launcher packages differ by OEM, so we can't hard-code them in XML):
  - Launchers: resolve the default home package at runtime via `PackageManager.resolveActivity(Intent.ACTION_MAIN + CATEGORY_HOME)`.
  - `com.whatsapp`, `com.whatsapp.w4b`, `com.android.settings` (+ OEM variants such as `com.samsung.android.settings…` if present), `com.android.chrome`, Saarthi itself, `com.android.systemui` (for dialogs, notification shade detection).
- **Deny-list** (sensitive): see 07. On these packages Saarthi never snapshots.

---

## 2. Event handling

| Event | Action |
|---|---|
| `TYPE_WINDOW_STATE_CHANGED` | New screen/dialog. Debounce 300 ms, then snapshot. |
| `TYPE_WINDOW_CONTENT_CHANGED` | Debounce 400 ms; re-snapshot only if screen signature changed or the current target node disappeared. |
| `TYPE_VIEW_SCROLLED` | Re-anchor the highlight (refresh target bounds) at ≤ 30 fps; no snapshot. |
| `TYPE_WINDOWS_CHANGED` | Detect IME (keyboard), split-screen, picture-in-picture, system dialogs. |
| `TYPE_VIEW_CLICKED` | Record which element the user tapped, for verification and wrong-tap recovery. |
| Events from Saarthi's own overlay windows | Ignored (filter by window ID / package). |

Debouncing matters: WhatsApp fires bursts of content-changed events (typing indicators, new messages, timestamps). Without debouncing, Saarthi would re-plan constantly.

---

## 3. Screen normalization

### 3.1 Traversal

1. `getWindows()` → pick the active application window plus any system dialog / popup window on top of it. Note IME presence separately.
2. Depth-first walk, keeping nodes that are **visible to user** and have at least one of: text, contentDescription, hint, clickable/long-clickable, checkable, editable, scrollable.
3. Collapse wrappers: if a clickable container has exactly one text child, merge into one element (WhatsApp list rows, Settings rows).
4. Cap at **60 elements**, prioritizing interactive ones, then by on-screen position (top→bottom).
5. Truncate any text to 80 characters.

### 3.2 Element schema (what leaves the device, after redaction)

```json
{
  "snapshot_id": "snap_000412",
  "package": "com.whatsapp",
  "activity_hint": "HomeActivity",
  "screen_signature": "a91c…",
  "ui_locale_guess": "en",
  "keyboard_visible": false,
  "sensitive": false,
  "elements": [
    {
      "id": "e7",
      "role": "image_button",
      "text": null,
      "desc": "More options",
      "view_id": "menuitem_overflow",
      "clickable": true,
      "checked": null,
      "enabled": true,
      "region": "top_right",
      "bounds_norm": [0.92, 0.04, 0.99, 0.09]
    }
  ],
  "truncated": false
}
```

- `id` is **snapshot-scoped** (`e0…e59`). The device keeps a map `id → AccessibilityNodeInfo` for that snapshot only.
- `bounds_norm` are 0–1 fractions of screen size. Absolute pixels stay on device.
- `region` is a 3×3 grid label (`top_left` … `bottom_right`) that helps the LLM speak positional cues.
- `screen_signature` = hash of package + window class + sorted set of top-20 labels. Used to detect "did the screen really change?".

### 3.3 Role mapping

| Android class / property | role |
|---|---|
| `Button`, `MaterialButton` | button |
| `ImageButton`, `ImageView` + clickable | image_button |
| `EditText` | text_field (and `isPassword` → `password_field`, value never read) |
| `CheckBox`, `Switch`, `ToggleButton` | toggle (with `checked`) |
| `RadioButton` | radio (with `checked`) |
| `TextView` clickable | link_or_row |
| `RecyclerView`, `ListView`, `ScrollView` + scrollable | list |
| `TabWidget` / selected tab | tab |
| Anything else | other |

### 3.4 Icon-only and unlabeled controls

- Most well-built apps label icon buttons (WhatsApp's overflow menu exposes a content description such as "More options"). Use `desc` and `view_id`.
- If an interactive node has no text, desc or useful view ID → mark `"label": null, "unlabeled": true`. The resolver may still pick it by `region_hint` + role, but the agent must describe it visually ("the three dots", "the camera icon") rather than by name.
- If more than 30% of interactive nodes are unlabeled, trigger the **visual fallback** (§4).

### 3.5 Phones with a Tamil (or other non-English) UI

Labels may appear in Tamil script. Implications:

- The matcher compares `view_id` hints first (language-independent), then labels in both languages (recipes carry Tamil and English label variants).
- `caption_text` must show the label **as it appears on that phone**. The agent gets `ui_locale_guess` and the actual label strings.

---

## 4. Visual fallback (OCR / vision)

| Situation | Method |
|---|---|
| Latin-script UI with poor accessibility labels | `AccessibilityService.takeScreenshot()` (API 30+) → ML Kit Text Recognition v2 (Latin) → merge text boxes with the node tree by bounds overlap |
| Tamil-script UI with poor labels | **ML Kit's on-device recognizer doesn't support Tamil script.** Use Gemini vision on a redacted, downscaled screenshot (opt-in setting, off by default) |
| Canvas/game/WebView without semantics | Same as above; if still nothing, explain the limitation honestly |
| `FLAG_SECURE` window (screenshot black or fails) | No visual fallback. Explain-only mode (see 07) |

Screenshot hygiene: downscale to ≤ 720 px on the long edge; black out password fields and any regions the Redactor flagged; never persist to disk; send only on the slow path.

API < 30: no `takeScreenshot`. MediaProjection requires a consent dialog each session, which is too confusing for the target user. **Minimum supported for visual fallback is Android 11**; on older phones Saarthi runs tree-only.

---

## 5. Overlay system

Three overlay windows, all `TYPE_ACCESSIBILITY_OVERLAY`, added via the service's `WindowManager`:

| Window | Flags | Contents |
|---|---|---|
| HighlightLayer | `FLAG_NOT_TOUCHABLE`, `FLAG_NOT_FOCUSABLE`, `FLAG_LAYOUT_IN_SCREEN`, full screen | Rounded rect around target (4 dp padding), 2 pulses then steady glow, pointing arrow from the card side |
| StepCard | `FLAG_NOT_FOCUSABLE`, touchable, wrap content | "Step 2 of 4", caption text in large type, buttons: 🔁 Repeat · 🎤 Talk · ✕ Stop |
| MicBubble | `FLAG_NOT_FOCUSABLE`, touchable, draggable, 64 dp | Mic, state ring (idle/listening/thinking/speaking) |

**Touch pass-through is mandatory.** The highlight sits exactly over the button the user must tap. If it isn't `FLAG_NOT_TOUCHABLE`, the user's tap hits our overlay and nothing happens.

### 5.1 Coordinate correctness

- `AccessibilityNodeInfo.getBoundsInScreen()` returns physical screen coordinates.
- The highlight window is full screen with `FLAG_LAYOUT_IN_SCREEN` and `layoutInDisplayCutoutMode = ALWAYS`, so window coordinates == screen coordinates. Verify on a notched phone and on a phone with gesture navigation vs 3-button nav.
- On rotation / fold / split-screen: tear down and recompute.

### 5.2 Step card placement algorithm

1. Target bbox T (screen coords), keyboard bbox K if visible, status/nav bar insets.
2. Candidate slots: bottom band, top band (below status bar), middle band.
3. Reject any slot that overlaps T expanded by 24 dp, or overlaps K.
4. Prefer the slot on the **opposite vertical half** from T, so the arrow has room.
5. If nothing fits (huge target, small phone): shrink the card to a one-line pill.
6. Card never covers the mic bubble; the bubble moves to the nearest free edge.

### 5.3 Re-anchoring

- On scroll / content change: `node.refresh()`; if bounds changed, animate the ring to new bounds (≤ 150 ms).
- If the node is gone or now invisible: hide the ring, keep the card text, and ask the resolver to find it again. If the resolver fails → slow path.
- If T is partially off-screen (e.g. under the nav bar), clip the ring and add "scroll a little" guidance.

### 5.4 Visual accessibility of the overlay itself

- Caption ≥ 22 sp, respects the user's system font scale (capped so the card fits).
- High-contrast palette: ring in amber (#FFB300) with a 2 dp dark outline so it shows on both light and dark app themes.
- Respect "Remove animations": no pulse, steady ring only.
- **TalkBack users**: if TalkBack is on, don't draw an arrow-only cue. Announce via `AccessibilityEvent.TYPE_ANNOUNCEMENT` and explain TalkBack's double-tap gesture in the instruction. Don't fight TalkBack's focus.

---

## 6. Off-screen and hard-to-reach targets

| Case | Detection | Guidance |
|---|---|---|
| Target in tree but below the fold | Node exists, `isVisibleToUser=false`, ancestor scrollable | Arrow over the list + "Konjam keela scroll pannunga" ("Scroll down a little"). Re-check after each scroll event |
| Target not in tree (lazy list) | Not found, list scrollable, recipe says it's on this screen | Same scroll guidance, max 3 rounds, then slow path |
| App not on home screen | Launcher snapshot has no WhatsApp icon | Offer **"Shall I open WhatsApp for you?"** (launch intent, low risk). If they decline: guide to app drawer ("swipe up from the bottom") |
| App in a launcher folder | Icon label is the folder name | Highlight the folder, then the icon |
| Target inside a bottom sheet / popup menu | `TYPE_WINDOWS_CHANGED` + new window | Snapshot the popup window, not the window beneath |
| Keyboard covering target | IME window bounds overlap T | "Press the back arrow once to close the keyboard", then re-check |

---

## 7. Verification signals (used after each user action)

| Signal | Strength | Example |
|---|---|---|
| Expected labels appear (`expected_after.any_of_labels`) | Strong | After tapping ⋮: "Settings", "Linked devices" visible |
| Package changed as expected | Strong | Launcher → `com.whatsapp` |
| Toggle/radio state changed | Strong | "Large" radio `checked=true` |
| `TYPE_VIEW_CLICKED` on the target node | Medium | User tapped the right thing, screen may still be loading |
| Screen signature changed but no expected labels | Weak → slow path | Unexpected screen |
| Nothing changed for 2 s after a click event | Medium | Tap didn't register / disabled control |

Completion for the font-size task: on the Chats settings screen, the "Font size" row's subtitle reads "Large", or the radio dialog shows "Large" checked before it closes.

---

## 8. Supported surfaces for the MVP

| Surface | Expected quality | Notes |
|---|---|---|
| Stock / OEM launchers | Good for icons; varies for folders | Resolve home package at runtime |
| WhatsApp | Good for menus and settings; message list rows are noisy | Never read message contents beyond what's needed; redact |
| Android Settings | Good, but OEM layouts differ heavily | Recipes per OEM family (Pixel/AOSP, Samsung One UI, Xiaomi HyperOS) |
| Chrome (normal pages) | Medium; depends on site semantics | Web content exposed through the a11y tree |
| Banking/UPI apps | **Not supported** | Explain-only, no screen reading (see 07) |

Measure each surface on the test-device matrix (see 08) before claiming support.

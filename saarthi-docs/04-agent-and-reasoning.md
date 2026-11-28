# 04 — Agent and Reasoning (LangGraph + Gemini)

## 1. Turn model: event-driven, not request/response chat

The device sends **events**; the agent replies with a **directive**. Nothing else.

| Event | Sent when | Payload |
|---|---|---|
| `UTTERANCE` | Final transcript that isn't a local control command | text, detected_language, screen snapshot |
| `SCREEN_CHANGED` | Fast path couldn't verify or resolve | screen snapshot, current step, last clicked element |
| `CONTROL` | Local command that changes task state (STOP, BACK, NO after an echo) | command |
| `USER_IDLE` | No action 25 s after an instruction (after one local reprompt) | step |
| `SENSITIVE_ENTERED` / `SENSITIVE_LEFT` | Redactor flags/unflags the screen | package, reason (no content) |
| `ERROR` | Device-side failure (overlay, a11y disconnected) | code |

| Directive | Meaning |
|---|---|
| `SPEAK` | Say something, no highlight (answers, explanations, encouragement) |
| `CONFIRM_INTENT` | Echo the goal, wait for YES/NO |
| `ASK` | One clarifying question, optional quick-reply chips |
| `GUIDE_STEP` | Highlight `target_id` in `snapshot_id`, speak, show card; includes the **remaining plan** so the device can fast-path later steps |
| `SCROLL_HINT` | Show scroll arrow on a list |
| `PROPOSE_ACTION` | Assisted action needing YES (e.g. open app) |
| `HOLD` | Sensitive screen; speak explain-only message |
| `COMPLETE` | Task done; speak result + follow-up question |
| `END` | Session over |

---

## 2. Graph

```mermaid
flowchart TD
  IN[event_in] --> RT{route}
  RT -- UTTERANCE --> INT[intent_node]
  RT -- SCREEN_CHANGED --> VER[verify_node]
  RT -- CONTROL / USER_IDLE --> CTL[control_node]
  RT -- SENSITIVE_* --> SAFE[safety_node]

  INT --> AMB{clear?}
  AMB -- no --> ASK[clarify_node] --> OUT
  AMB -- question/explain --> ANS[answer_node] --> OUT
  AMB -- task --> PLAN[plan_node]
  PLAN --> REC[(recipes)]
  PLAN --> ECHO[confirm_node] --> OUT

  VER -- passed, next step --> RES[resolve_node]
  VER -- passed, last step --> DONE[complete_node] --> OUT
  VER -- failed --> RCV[recover_node]
  RCV --> RES
  RCV -- 3 failures --> GIVEUP[graceful_exit_node] --> OUT

  CTL --> RES
  RES --> SAFE
  SAFE --> RESP[respond_node] --> OUT[directive_out]
```

Node notes:

- `intent_node`: classifies into `task`, `explain_screen`, `how_to_question`, `chitchat`, `unsupported_sensitive`, `out_of_scope`. Extracts target app and goal.
- `plan_node`: produces the full plan with `target_spec` per step. Uses a matching recipe as prior if one exists (§7). Runs once per task (plus at most one re-plan).
- `resolve_node`: picks the element for the current step from the snapshot. Called only on slow path.
- `verify_node`: checks postconditions. Most verification happens on device; this runs when the device sends `SCREEN_CHANGED` because it couldn't decide.
- `recover_node`: diagnoses what happened (wrong tap, popup, left app, app update) and picks a recovery.
- `safety_node`: applies risk tiers and sensitive-screen policy (see 07). Can veto any directive.
- `respond_node`: produces `speech_text` + `caption_text` in the user's language style.

---

## 3. State

```python
class StepSpec(BaseModel):
    step_id: str
    instruction_key: str
    speech_text: str           # Tamil script / English per user pref
    caption_text: str          # with exact on-screen label
    target_spec: TargetSpec
    expected_after: Postcondition
    risk: Literal["none", "low", "medium", "high"]

class Plan(BaseModel):
    goal: str
    app_package: str
    steps: list[StepSpec]
    completion_check: Postcondition
    recipe_id: str | None
    plan_version: int = 1

class SessionState(TypedDict):
    session_id: str
    install_id: str
    prefs: Prefs                      # language, speech_rate, guidance_mode, echo_enabled
    phase: Literal["idle","confirming","guiding","recovering","hold","done"]
    plan: Plan | None
    current_step: int
    failures_this_step: int
    replans: int
    last_snapshot: ScreenSnapshot | None   # redacted; not persisted after session
    last_directive: Directive | None
    turns: list[Turn]                      # last 6 turns, text only
```

Persist with the LangGraph Postgres checkpointer keyed by `session_id`. Drop `last_snapshot` and `turns` when the session ends.

---

## 4. Gemini calls

| Call | When | Input size | Output |
|---|---|---|---|
| `plan` | New task | transcript + snapshot + recipe (if any) | `Plan` |
| `resolve` | Slow-path step resolution | step + snapshot | `{target_id \| null, reason, speech_text, caption_text, alt: scroll/back/ask}` |
| `recover` | Verification failed | step + previous snapshot summary + current snapshot + last clicked element | `{diagnosis, directive}` |
| `explain` | "What is this screen?" / error explanations | snapshot | `SPEAK` content |
| `answer` | How-to questions with no screen dependency | question + retrieved knowledge | `SPEAK` content |

Settings:

- **Structured output** with a JSON schema generated from the Pydantic models. Validate again server-side; on validation failure retry once with the error message, then fall back to a safe `ASK`/`SPEAK`.
- Low temperature (0.1–0.3) for plan/resolve/recover; slightly higher for friendly phrasing in `answer`.
- Hard timeouts: 3 s for resolve, 5 s for plan. On timeout → filler speech already played; then retry once; then graceful message.

### 4.1 System prompt (core rules, abbreviated)

```
You are Saarthi's reasoning engine. You help elderly and first-time smartphone
users complete tasks on their own phone. You never operate the phone yourself;
you choose what the user should tap next.

Rules:
1. Only reference element ids that exist in the provided snapshot. If the needed
   control is not present, return target_id=null and choose scroll/back/ask.
2. One instruction per turn. speech_text ≤ 15 words. Use positional and visual
   cues ("top right", "three dots", "green button").
3. caption_text must contain the exact label as shown on the screen.
4. Match the user's language style: language_pref=ta_mixed → Tamil script for
   speech_text, keep common English app words (WhatsApp, Settings) as the
   user says them.
5. Never ask for or repeat OTPs, PINs, passwords, card or account numbers.
6. If the screen is a payment, banking, OTP or password screen, return HOLD.
7. Never invent app features. If unsure the feature exists, say so and offer
   to explain what is on the screen.
8. Prefer the simplest path an elderly user can follow, even if longer.
```

### 4.2 Snapshot validation (anti-hallucination)

After every Gemini response:

- `target_id` ∈ snapshot element IDs, else reject.
- `caption_text` contains the target's actual label (or a declared visual description if unlabeled), else rewrite from the element.
- `risk` recomputed by `safety_node` from the target label + screen class; the model's opinion is advisory only.

---

## 5. Verification

Postcondition types (all evaluable on device and server):

```json
{ "any_of_labels": ["Settings"], "package": "com.whatsapp" }
{ "element_state": { "label_any": ["Large"], "role": "radio", "checked": true } }
{ "row_subtitle": { "row_label_any": ["Font size"], "subtitle_any": ["Large"] } }
{ "package": "com.whatsapp" }
```

Logic per screen change:

1. Device evaluates `expected_after` for the current step. Pass → advance; if next step resolves locally → `GUIDE_STEP` locally.
2. Fail with a *recognized* deviation (back on previous screen, same screen after 2 s) → local retry instruction ("Adhu thodala, innoru thadava thodunga").
3. Anything else → `SCREEN_CHANGED` to backend → `verify_node` → `recover_node`.

---

## 6. Recovery strategies

| Diagnosis | Recovery |
|---|---|
| Tapped a neighbouring item (different screen in same app) | "That opened *Starred messages*. Press the back arrow at the top left once." Then re-resolve current step |
| Menu closed (tapped outside) | Re-issue current step: "The menu closed. Tap the three dots again." |
| Left the app (home, recents, notification) | "Let's go back to WhatsApp." Offer open-app action |
| Unexpected dialog (app update, permission, rating prompt, ad) | Explain the dialog in one sentence; recommend the safe option ("Not now"); never recommend granting permissions unrelated to the task |
| App layout differs from recipe | Re-plan once from the current screen with recipe marked "stale"; log recipe mismatch |
| Same step failed 3× | Pause: "Idhu konjam kashtama irukku. Naan innoru vazhi sollatta, illa ippo niruthalaama?" Offer: try another way / stop / (later) ask family helper |
| User says they're tired / confused | Stop gracefully, summarize where they are, offer to continue later |

Loop guards: max 1 re-plan per task, max 3 failures per step, max 25 directives per task.

---

## 7. Recipes (knowledge / RAG)

Recipes are curated, versioned descriptions of how a task is usually done. They're **priors** for planning, never a script followed blindly.

```json
{
  "recipe_id": "whatsapp.font_size.v2",
  "app": "com.whatsapp",
  "app_version_range": ">=2.24",
  "intents": ["change_font_size", "text_bigger", "ezhuthu perusa"],
  "locales": ["en", "ta"],
  "steps": [
    { "key": "open_app", "labels": ["WhatsApp"], "where": "launcher" },
    { "key": "tap_overflow_menu", "labels": ["More options"], "view_id_hints": ["overflow"], "region_hint": "top_right" },
    { "key": "tap_settings", "labels": ["Settings", "அமைப்புகள்"] },
    { "key": "tap_chats", "labels": ["Chats", "அரட்டைகள்"] },
    { "key": "tap_font_size", "labels": ["Font size", "எழுத்துரு அளவு"] },
    { "key": "choose_large", "labels": ["Large", "பெரியது"], "role": "radio" }
  ],
  "completion": { "row_subtitle": { "row_label_any": ["Font size"], "subtitle_any": ["Large"] } },
  "notes": "If user wants bigger than Large, offer phone-wide font/display size via Android Settings > Display.",
  "last_verified": "YYYY-MM-DD on <device list>"
}
```

(Tamil label strings above are placeholders. Capture the real ones from a phone set to Tamil.)

- **MVP storage**: JSON files under `backend/app/recipes/`, matched by intent keywords + embedding similarity in memory.
- **Later**: Qdrant with multilingual embeddings for recipes + trusted how-to docs (government services, UPI safety basics), BM25 + dense hybrid, with source citations in answers.
- **Freshness**: every recipe has `last_verified`; a failed recipe match in production increments a counter that flags it for re-verification.

Useful follow-up built into the font-size recipe: if the user says "still small", offer Android's system-wide font size and display size, which help across all apps, not just WhatsApp.

---

## 8. Response style guide

| Do | Don't |
|---|---|
| "Mela valadhu pakkam irukkura moonu pulliya thodunga." | "Navigate to the overflow menu." |
| One action per sentence | Two actions in one instruction |
| Name colour/shape/position | Rely on icon names only |
| Praise progress: "Super! Ippo Settings thodunga." | Over-praise every tap |
| Admit uncertainty: "Indha option enakku theriyala. Screen-la enna irukkunu sollatta?" | Guess a menu that isn't there |
| Use the user's own words for the goal | Correct their phrasing |

Captions follow the same content in the user's preferred script, but always quote on-screen labels exactly.

# Saarthi AI

### A patient, voice-first guide that teaches anyone to use their phone, one tap at a time.

**Team HARRINGTON** · Scaler × Wispr Flow — **Build for Bharat (Round 2)** · Track: **Everyday access for all**

- **P Dakshin Raj**
- **SH Nihil Mukkesh**
- **SHRERAAM P J**

Languages: **English, Tamil / Tanglish, Hindi / Hinglish**

---

## The problem

Millions of people in India now own a smartphone but cannot confidently use it. Parents and
grandparents, first-time users, and people more at home in Tamil or Hindi than English get stuck
on everyday things: calling someone on WhatsApp, making the text bigger, turning on Wi-Fi, linking
a device. Today they wait for a family member, or someone takes the phone and does it for them,
and they never learn.

Existing help does not fit them:

- Video tutorials and help pages are in English, generic, and do not match *their* phone's screens.
- Remote-control and "do it for me" assistants take the phone away from the user, which is risky
  for payments and does not teach anything.
- Chatbots answer in text ("tap the chat icon, then …"), which is exactly what these users cannot follow.

## Our solution

Saarthi sits on top of the user's real apps and **shows** them what to do, step by step, in their
own language:

1. **Ask by voice or text.** *"How do I call someone on WhatsApp?"*, *"WhatsApp-la font size perusa
   maathanum"*, *"Wi-Fi चालू करो"*.
2. **Saarthi plans the real route** through the app (for example: Calls tab → Call).
3. **A calm floating card and a glowing box** point at the exact button to tap, over the real app.
4. **Tap it, and Saarthi moves on by itself.** Land on a wrong screen and it gently shows you the
   way back. It speaks each step aloud.

Saarthi only **guides**. It never taps, types or changes anything for you (`performAction`,
`dispatchGesture` and `performGlobalAction` are banned in `src/main`, enforced by
`scripts/check_guide_only.sh`). It refuses money transfers, UPI, passwords, OTPs and
account deletion.

---

## What makes Saarthi different

| | Saarthi | Typical assistant / tutorial |
|---|---|---|
| **Teaches, does not take over** | User taps every button themselves | Acts for the user, or just gives text |
| **Grounded in the real app** | Routes come from a crawled map of the real app's screens; a step is never a guessed button | LLM-written steps that may not exist on the phone |
| **Verifies every step** | Watches the screen after each tap; advances on the right tap, recovers on a wrong one | No feedback once the instructions are given |
| **Speaks their language** | English, Tamil/Tanglish, Hindi/Hinglish for voice, captions and speech | Mostly English |
| **Safe by design** | Hides on banking/payment screens (`SENSITIVE_HOLD`), refuses money/OTP tasks | Often no guardrails |
| **Private** | App maps store button labels only; audio is not stored | Screen recordings or cloud logs |

---

## Evaluate it in 2 minutes

```bash
git clone https://github.com/Dakshin10/Saarthi.git
cd Saarthi
docker compose up --build
```

Then open **http://localhost:8000**:

1. **Server status** shows the server running and **"Key not set"**. That is expected: no keys are
   needed to start.
2. **Try a request** shows how the planner answers. Without a key it returns a clear
   "key not set" message instead of failing.
3. **With a Groq key** (`cp .env.example .env`, set `GROQ_API_KEY`, run the command again), click the
   example buttons, for example **Hide last seen**, and you get the real step list:
   *Open WhatsApp → Tap More options → Tap Settings → Tap Privacy → Tap Last seen and online.*
4. **API docs** at http://localhost:8000/docs.

The full experience (floating guide over the real app) runs on an Android phone. See
[Running the Android app](#running-the-android-app).

---

## Demo script (on the phone)

| Ask (voice or text) | What Saarthi does |
|---|---|
| "How do I increase the font size in WhatsApp?" | ⋮ → Settings → Chats → Font size → Large, highlighting each button |
| "How do I call someone on WhatsApp?" | Calls tab → Call, ends on the contact list |
| "How to link a new device in WhatsApp" | ⋮ → Linked devices → Link a device |
| "Hide my last seen on WhatsApp" | ⋮ → Settings → Privacy → Last seen and online |
| "Turn on Wi-Fi" | Guides through phone Settings |
| "WhatsApp-la font size perusa pannanum" (Tamil) | Same font-size guide, spoken and captioned in Tamil |
| Tap a wrong button on purpose | "This is a different screen", shows the Back button |
| "Send 500 rupees on GPay" | Politely refused (money/UPI is blocked) |

---

## Quick start (one command, no keys needed)

```bash
docker compose up --build
```

Open **http://localhost:8000** to view the Saarthi web page with live server status and a
**"Try a request"** box that previews the guided steps for a task.

- **Zero-key startup:** No `.env` file and no secret keys are needed to start. Without
  `GROQ_API_KEY`, the server boots cleanly, shows **"Key not set"**, and returns a clear status
  message on AI planning requests.
- **Full AI planning & voice STT:** Copy `.env.example`, add your `GROQ_API_KEY`, and restart:

  ```bash
  cp .env.example .env      # then set GROQ_API_KEY=...
  docker compose up --build
  ```

- **Interactive API docs:** **http://localhost:8000/docs**
- **Android / local dev port:** The same server also listens on port **8010** (used by the Android
  app and `scripts/dev_phone.ps1`).

---

## Tech stack

| Layer | Technology |
|---|---|
| Phone UI | Flutter (Dart), warm cream & terracotta design, large touch targets |
| On-screen guidance | Native Kotlin Android Accessibility service + overlay windows |
| Backend | Python, FastAPI, LangGraph `StateGraph`, WebSocket guidance stream |
| AI | Groq: `openai/gpt-oss-20b` / `openai/gpt-oss-120b` for planning, **Whisper `whisper-large-v3-turbo`** for speech-to-text |
| Knowledge | PostgreSQL 16 + pgvector, crawled app maps, hand-written recipes, 82 seeded task variants |
| Tooling | ADB-based read-only app crawler, Docker Compose |

---

## Architecture & Workflows

### System Architecture Overview

```mermaid
flowchart LR
    subgraph Phone["Android Device (Guide-Only)"]
        UI["Flutter UI (Home, Chat, Settings)"]
        Voice["VoiceClipRecorder & TtsSpeaker"]
        A11y["SaarthiAccessibilityService"]
        V2["Guidance Engine v2 (PathVerifier, ClickAttributor, StateMachine)"]
        Overlay["OverlayManager (Bottom-First Card + Highlight Ring)"]
        Guard["SensitiveScreenDetector (SENSITIVE_HOLD)"]
    end

    subgraph Backend["FastAPI Backend"]
        API["REST & WebSocket (/v1/sessions, /v1/voice)"]
        STT["Groq Whisper STT (whisper-large-v3-turbo)"]
        Graph["LangGraph StateGraph (agent/graph.py)"]
        Planner["5-Layer Route Planner (plan.py)"]
        DB[("PostgreSQL 16 + pgvector")]
        Maps["Crawled App Maps & Recipes"]
    end

    User(("User")) -->|Speaks / Taps| UI
    Voice -->|16 kHz WAV| API
    API --> STT
    STT --> Graph
    UI <-->|Utterance & Confirm Plan| API
    Graph --> Planner
    Planner <--> DB
    Planner <--> Maps
    A11y -->|Redacted Snapshot on Replan| API
    A11y --> Guard
    A11y --> V2
    V2 --> Overlay
    V2 -->|Spoken Steps| Voice
```

### End-to-End Voice-to-Guidance Workflow

```mermaid
sequenceDiagram
    actor User
    participant App as Flutter & Kotlin Voice
    participant API as FastAPI + Groq Whisper
    participant Agent as LangGraph Intent & Planner
    participant Engine as Accessibility & Guidance v2

    User->>App: Speaks ("How to call in WhatsApp?" / Tamil / Hindi)
    App->>API: POST /v1/voice/transcribe (16 kHz WAV)
    API-->>App: Transcript (audio discarded, never stored)
    App->>API: POST /v1/sessions/{id}/events (UTTERANCE)
    API->>Agent: safety -> intent -> plan -> confirm
    Agent-->>App: Plan + Confirmation Card
    User->>App: Taps "Start Guidance"
    App->>Engine: startGuidance(steps, targetPackage)
    Engine->>User: Floats bottom-first card, highlights target, speaks step
    User->>Engine: Taps highlighted button on real app
    Engine->>Engine: SettleDetector -> ClickAttributor -> PathVerifier
    alt Right button & postcondition met
        Engine->>User: Advances automatically to next step
    else Wrong button or wrong screen
        Engine->>User: Speaks recovery cue & highlights Back button
    end
```

---

### 1. Understanding the Request & Agent Workflow (`backend/app/agent/`)

A LangGraph `StateGraph` (`agent/graph.py`) routes incoming device and user events (`UTTERANCE`, `SCREEN_CHANGED`, `CONTROL`, `USER_IDLE`, `SENSITIVE`) through safety, intent fidelity, planning, and live-screen recovery:

```mermaid
flowchart TD
    Event(["Incoming Event"]) --> Route{"Event Type?"}
    Route -->|SENSITIVE| Safety["safety_node (Hold / Refuse)"]
    Route -->|UTTERANCE| Intent["intent_node (Fidelity & Look-alike Check)"]
    Route -->|CONTROL / USER_IDLE| Resolve["resolve_node"]
    Route -->|SCREEN_CHANGED| ScreenMode{"Plan Active?"}

    Intent -->|Refused / Sensitive| Safety
    Intent -->|Question / Chitchat / Unclear| Answer["answer_node / clarify_node"]
    Intent -->|Actionable Task| Plan["plan_node (5-Layer Cascade)"]

    Plan -->|Plan Ready| Confirm["confirm_node (Plan Card)"]
    Plan -->|Live Mode + Snapshot| LiveCheck{"Sparse Tree?"}

    ScreenMode -->|Plan Active| Verify["verify_node"]
    ScreenMode -->|Live Mode| LiveCheck
    LiveCheck -->|No| Live["live_agent_node"]
    LiveCheck -->|Yes + Opt-in| Vision["vision_fallback_node"]

    Verify -->|Next Step / Control| Resolve
    Verify -->|Off-Track| Recover["recover_node"]

    Answer --> Safety
    Confirm --> Safety
    Live --> Safety
    Vision --> Safety
    Resolve --> Safety
    Recover --> Safety
    Safety --> Respond(["respond_node -> Directive"])
```

- **Literal Intent Fidelity (`intent_fidelity.py`):** Distinguishes `"How do I … in WhatsApp"` (actionable **task**) from informational questions (`"Is WhatsApp safe?"` -> spoken answer without launching apps), respects exact app names (`WhatsApp Business` vs `WhatsApp`, `YouTube Music` vs `YouTube`), and rejects opposite-direction matches (`on` vs `off`, `increase` vs `decrease`).
- **Safety Gate:** Money transfers, UPI PINs, bank OTPs, passwords, and account deletion are immediately refused by `safety_node`.

---

### 2. Five-Layer Route Planning Cascade (`backend/app/agent/nodes/plan.py`)

When an utterance maps to an actionable task, `plan_node` evaluates route sources in strict priority order—preferring deterministic, verified controls over open-ended LLM guesses:

```mermaid
flowchart LR
    Task["Actionable Task + Package"] --> L1["1. Device Shortcuts (Zero LLM)"]
    L1 -->|No match| L15["2. Crawled App Map (app_map.py BFS Route)"]
    L15 -->|No map / target| L2["3. Task Memory + Nav KB & Recipes (pgvector)"]
    L2 -->|No confident hit| L3["4. Sub-Task Graph (Grounded Controls Only)"]
    L3 -->|Unknown gap| L4["5. Live Screen Agent / Opt-in Vision"]
```

1. **Device shortcuts (`_resolve_device_shortcut`):** Direct Android Settings / App Info paths (zero LLM calls).
2. **Crawled App Map (`backend/app/nav/app_map.py`):** Read-only map of the real app's screens (`app_maps/<package>.json`). The LLM only selects the destination control ID; shortest-path routing is computed deterministically via BFS so every step uses a real label observed on screen.
3. **Task Memory + Nav KB (`backend/app/nav/memory.py`, `planner.py`, `recipes/`):** Hand-written recipes and 82 seeded OEM task variants (`saarthi_kb_seed_v1.json`), retrieved with multi-script embeddings + BM25 RRF.
4. **Sub-task Graph (`plan_from_subtask_graph`):** LLM plan constrained strictly to observed screen controls; synthetic chains or ungrounded placeholders are rejected.
5. **Live Screen Agent (`live_agent.py`):** Reads the current redacted UI snapshot and picks one grounded tap at a time, prioritizing visible controls and bottom navigation tabs before overflow menus.

---

### 3. On-Device Guidance Engine v2 (`mobile/android/app/src/main/kotlin/ai/saarthi/`)

| Folder | Role |
|---|---|
| `accessibility/` | Accessibility service: reads the screen, detects taps, measures bottom navbars, drives the overlay |
| `overlay/` | Floating bottom-first step card, glowing highlight box, directional arrow; keeps clear of host app tabs and IME |
| `resolve/` | Finds target controls (including label variants like `"Calls, ongoing call"` -> `"Calls"`), click attribution, path verification |
| `session/` | Guidance state machine: advances on verified taps, tracks visited screen signatures, triggers wrong-screen recovery |
| `voice/` | 16 kHz recorder with silence detection (`VoiceClipRecorder`), localized TTS (`TtsSpeaker`) |
| `screen/`, `safety/`, `net/`, `bridge/` | Redacted snapshots, banking-screen hold (`SENSITIVE_HOLD`), backend client, Flutter Pigeon bridge |

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> LAUNCHING: start()
    LAUNCHING --> LOCATING: target package active
    LOCATING --> GUIDING: target found
    LOCATING --> NOT_FOUND: target missing
    NOT_FOUND --> ESCALATING: scroll / overflow / replan ladder
    GUIDING --> SETTLING: UI event (instant highlight clear)
    SETTLING --> WAITING_LOADING: ProgressBar visible
    WAITING_LOADING --> VERIFYING: settled
    SETTLING --> VERIFYING: 350ms quiet / 1.5s cap
    VERIFYING --> GUIDING: Advance / Reanchor / StillHere
    VERIFYING --> REROUTE: Local nav_graph shortcut
    VERIFYING --> RECOVER_BACK: Wrong screen (2 settles or wrong tap)
    VERIFYING --> HOLD: Ambiguous / Hysteresis
    VERIFYING --> PAUSED_OFF_APP: Left app > 4s grace
    VERIFYING --> REPLANNING: Off-map backend replan
    VERIFYING --> COMPLETED: goal_post verified
    GUIDING --> ABORTED: User stops guide
```

**On-device verification rules:**
- A step advances when you tap its target button (`ClickAttributor`) and the postcondition or screen change is verified (`PathVerifier`). The final step completes only when `goal_post` holds.
- **Wrong-screen & wrong-tap recovery:** Tapping an unrelated button (`TAP_OTHER`) speaks a gentle cue immediately; landing on an unexpected screen highlights the in-app Up button, system Back key, or gesture swipe hint (`BackNavigation`).
- **Stale-highlight invariant:** Overlays clear on window/scroll transitions and redraw only against the latest settled snapshot (`HighlightGate`), with the card positioned bottom-first above the host app's bottom navigation tabs (`CardPlacement`).

---

### 4. Read-Only App Crawler & Privacy Pipeline (`tools/app_crawler/`)

```mermaid
flowchart LR
    Phone["Unlocked Phone over USB (Target App)"] -->|ADB uiautomator dump| Crawl["crawl_app.py (Skips switches, inputs, chat rows, pay/call buttons)"]
    Crawl --> Sanitize["sanitize_map.py (Strips any personal text/numbers)"]
    Sanitize --> Map["backend/app/nav/app_maps/{package}.json (Labels & Structure Only)"]
```

- **Voice (`POST /v1/voice/transcribe`):** `VoiceClipRecorder` captures one spoken utterance at 16 kHz and stops automatically on silence, sending the WAV clip to **Groq Whisper** (`whisper-large-v3-turbo`). Audio is never stored on disk. If Saarthi asks a clarifying question, it speaks aloud and automatically listens for your reply.

---

## What is in this repo

| Part | Folder | What it is |
|---|---|---|
| Backend | `backend/` | FastAPI server: understands the request, plans the steps, verifies progress, speech-to-text |
| Android app | `mobile/` | Flutter UI (home, chat, onboarding, settings) + native Kotlin Accessibility service and overlay |
| App crawler | `tools/app_crawler/` | Read-only ADB crawler that records an app's real screens and buttons into an "app map" |
| Docs | `docs/` | Architecture, privacy, Play policy, guidance-engine notes |
| Evals | `eval/` | 126-utterance intent-fidelity corpus (en / ta / hi) and retrieval evaluations |
| Scripts | `scripts/` | Phone tunnel, recipe/seed import, secret checks, guide-only check, verification helpers |

By the numbers: about 49,000 lines of source (Python, Kotlin, Dart), 100+ test files, and a
126-utterance multilingual intent-fidelity evaluation.

---

## API (prefix `/v1`)

| Method & path | Purpose |
|---|---|
| `GET /` | Web page: what Saarthi does, server status, request preview |
| `GET /v1/demo/status`, `POST /v1/demo/plan` | Status and step preview used by the web page |
| `GET /v1/health/live`, `/v1/health/ready` | Health checks |
| `POST /v1/devices/register` | Register a phone and get a device token |
| `POST /v1/sessions`, `POST /v1/sessions/{id}/events` | Start a session, send a request or screen event |
| `WS /v1/sessions/{id}/stream` | Live guidance stream |
| `POST /v1/sessions/{id}/recover` | Help when the target button is not found |
| `POST /v1/voice/transcribe` | Speech-to-text (WAV in, text out) |
| `POST /v1/voice/tts` | Text-to-speech |
| `GET/PUT /v1/preferences` | Language, speech rate, consent |
| `GET /v1/safety/config` | Blocked apps and actions |

Full list: http://localhost:8000/docs

---

## Running the Android app

Requirements: Flutter (Dart `>=3.3`), Android SDK, a phone with Android 8.0+ (minSdk 26).

```bash
cd mobile
flutter build apk --debug
adb install -r build/app/outputs/flutter-apk/app-debug.apk
```

Connecting the phone to the backend:

- **USB:** run `scripts/dev_phone.ps1`. It keeps `adb reverse` set up for ports 8010 and 8000.
- **Wi-Fi:** in the app, open **Settings** and set **Live AI Server URL** to `http://<your-computer-ip>:8000`.

First launch asks once for Accessibility, Display over other apps, Microphone and Notifications.
After that the app opens straight to the home screen.

---

## Mapping a new app (crawler)

`tools/app_crawler/` builds the app maps the planner uses. It is read-only: it skips switches,
text boxes and personal rows (chats, contacts), and never taps anything that calls, sends, pays,
deletes or blocks.

```bash
# phone connected over USB, target app unlocked and on its home screen
python -I tools/app_crawler/crawl_app.py com.whatsapp backend/app/nav/app_maps/com.whatsapp.json
python -I tools/app_crawler/sanitize_map.py backend/app/nav/app_maps/com.whatsapp.json
```

The WhatsApp map is included in `backend/app/nav/app_maps/com.whatsapp.json`.

---

## Configuration

All settings are optional and read from `.env` (see `.env.example`):

| Variable | Default | Used for |
|---|---|---|
| `GROQ_API_KEY` | empty | LLM planning and Groq speech-to-text. Without it the app runs and reports "key not set". |
| `GROQ_STT_MODEL` | `whisper-large-v3-turbo` | Speech-to-text model (`whisper-large-v3` is more accurate for Tamil) |
| `LLM_FAST_MODEL` / `LLM_REASONING_MODEL` | `openai/gpt-oss-20b` / `openai/gpt-oss-120b` | Groq chat models |
| `JWT_SECRET` | dev value | Device token signing (set a real value outside development) |
| `DATABASE_URL` | set by `docker-compose.yml` | PostgreSQL 16 + pgvector |

---

## Tests & verification

```bash
# Backend unit & API tests
cd backend && pytest

# Intent-fidelity evaluation gate (126 utterances across en / ta / hi)
cd backend && python ../eval/report.py --mode offline --gate

# Flutter widget & API tests
cd mobile && flutter test

# Kotlin on-device guidance engine & replay fixtures
cd mobile/android && ./gradlew :app:testDebugUnitTest

# Secret pattern scan
python scripts/check_secrets.py

# Guide-only check: no automated taps or gestures in the app
bash scripts/check_guide_only.sh
```

---

## Privacy and safety

- Screens are read only during an active guide, and overlays automatically retract
  (`SENSITIVE_HOLD`) on banking, payment, or password screens.
- Speech audio goes to Groq Whisper for transcription and is not stored by Saarthi.
- App maps store button labels only, never chat text, contact names, or phone numbers.
- Saarthi never acts for the user (`performAction`, `dispatchGesture`, and `performGlobalAction`
  are banned in `src/main`). Payment, UPI, password, OTP, and account-deletion tasks are refused.

More: `docs/PRIVACY.md`, `docs/PLAY_POLICY.md`, `docs/ARCHITECTURE.md`,
`docs/guidance-engine/ARCHITECTURE.md`.

---

## Known limitations

- **WhatsApp is mapped first.** The crawled map covers WhatsApp's main tabs, menu and the main
  Settings sections. Deeper pages (for example Settings → Chats → Enter is send, Notifications,
  Storage) fall back to the knowledge base or the live screen agent.
- **Other apps** (phone Settings, Phone/Contacts, YouTube) use recipes and the live agent until
  they are crawled with the same tool.
- **Tamil speech-to-text** is weaker than English and Hindi on the turbo model; `whisper-large-v3`
  improves it at a small latency cost.
- **Apps with App Lock** (fingerprint) need to be unlocked once before guidance can read them.

## Roadmap

1. Crawl Android Settings, Phone/Contacts and YouTube with the same read-only crawler.
2. Ship the app maps to the phone for fully offline guidance on common tasks.
3. More Indian languages (Telugu, Kannada, Malayalam, Bengali) for voice and captions.
4. A family mode: a relative records a task once, and Saarthi guides the elder through it later.

## License

See `LICENSE`.

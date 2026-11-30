# Saarthi 

**Saarthi AI helps first-time and elderly smartphone users navigate apps independently through simple voice instructions and visual guidance. Just tell Saarthi what you want to do in English, Tamil, or Hindi, and it will guide you step by step, highlighting the exact button to tap with a gold spotlight and explaining each action aloud. You stay in control of your phone, tapping each button yourself, while Saarthi makes everyday smartphone tasks simpler, safer, and more accessible.**

---

## Team HARRINGTON

**Scaler × Wispr Flow: Build for Bharat (Round 2)**<br>
Track: *Everyday Access for All*

**Team Members**
- P Dakshin Raj
- SH Nihil Mukkesh
- Shreraam P J

---

## 📺 YouTube Demo Video

**Watch our working prototype in action on a real Android device (under 3 mins):**

[![Watch Saarthi AI Demo](https://img.youtube.com/vi/Vfgu36nvVhE/hqdefault.jpg)](https://www.youtube.com/watch?v=Vfgu36nvVhE)

▶️ **YouTube Link:** [https://www.youtube.com/watch?v=Vfgu36nvVhE](https://www.youtube.com/watch?si=IprJKZ_LS4GwGkUM&v=Vfgu36nvVhE&feature=youtu.be)

---

## The problem

Millions of first-time and elderly smartphone users in India get stuck on everyday tasks: calling
on WhatsApp, making text bigger, turning on Wi-Fi. Help today is English text or video that does not
match their screen, or someone takes the phone and does it for them, so they never learn.

## Our solution

Ask Saarthi by voice: *"How do I call someone on WhatsApp?"*, *"WhatsApp-la font size perusa
maathanum"*, *"Wi-Fi चालू करो"*. Saarthi plans the real route through the app, then floats a calm
card over the real app with a glowing box on the exact button to tap. **Tap it, and Saarthi moves to
the next step by itself.** Land on a wrong screen and it shows the way back. Every step is spoken.

**Why it is different**

- **Teaches, never takes over.** The user taps every button. Automated taps are banned in the app
  (`performAction`, `dispatchGesture`, `performGlobalAction`), checked by `scripts/check_guide_only.sh`.
- **Grounded in the real app.** Routes come from a read-only crawl of the app's real screens, so a
  step is never an invented button.
- **Verifies every step** on the phone after each tap: advance, stay, or recover.
- **Safe and private.** Hides on banking and payment screens, refuses money, UPI, password and OTP
  tasks, and stores no audio or chat content.

---

## Run it (one command, no keys)

```bash
git clone https://github.com/Dakshin10/Saarthi.git
cd Saarthi
docker compose up --build
```

Open **http://localhost:8000**:

- The page shows what Saarthi does, live **server status**, and a **"Try a request"** box.
- Without keys the server starts normally and shows **"Key not set"**. No `.env` is needed.
- With a key the box returns the real guided steps, for example *Hide last seen* gives:
  *Open WhatsApp → Tap More options → Tap Settings → Tap Privacy → Tap Last seen and online*.

  ```bash
  cp .env.example .env      # set GROQ_API_KEY=...
  docker compose up --build
  ```

- API docs: http://localhost:8000/docs. Port **8010** serves the same server for the Android app.

---

## Architecture

```mermaid
flowchart LR
    User(("User"))

    subgraph Phone["Android phone (guide-only)"]
        UI["Flutter UI<br/>Home · Chat · Settings"]
        Rec["VoiceClipRecorder<br/>16 kHz, stops on silence"]
        A11y["SaarthiAccessibilityService<br/>reads screen · detects taps"]
        Engine["Guidance engine<br/>ClickAttributor · PathVerifier<br/>step memory · recovery"]
        Overlay["Overlay<br/>step card + highlight box"]
        Guard["SensitiveScreenDetector<br/>banking / payment hold"]
    end

    subgraph Server["FastAPI backend (Docker)"]
        API["REST + WebSocket /v1"]
        STT["Groq Whisper<br/>speech-to-text"]
        Graph["LangGraph agent<br/>intent · plan · verify · safety"]
        Know[("PostgreSQL + pgvector<br/>app maps · recipes · KB")]
    end

    User -->|speaks / taps| UI
    UI --> Rec
    Rec -->|WAV| API --> STT
    STT -->|transcript| UI
    UI -->|request| API --> Graph
    Graph <--> Know
    Graph -->|plan| UI
    UI -->|start guidance| A11y
    A11y --> Guard
    A11y --> Engine --> Overlay
    A11y -.->|screen updates, replan| API
```

| Part | Where | Role |
|---|---|---|
| Flutter app | `mobile/lib/` | Home, chat, onboarding, settings; talks to the backend; MethodChannel bridge to Kotlin |
| Guidance engine | `mobile/android/app/src/main/kotlin/ai/saarthi/` | Accessibility service, overlay, target finding, step verification |
| Agent | `backend/app/agent/` | LangGraph `StateGraph`: intent, planning, verification, safety |
| Planner | `backend/app/agent/nodes/plan.py`, `backend/app/nav/` | Route planning from app maps, recipes and knowledge base |
| Crawler | `tools/app_crawler/` | Builds app maps from a real phone, read-only |

---

## How a request becomes a guide

```mermaid
sequenceDiagram
    actor User
    participant App as Flutter app
    participant API as FastAPI + Groq
    participant Agent as LangGraph agent
    participant Guide as Phone guidance engine

    User->>App: "How do I call someone on WhatsApp?"
    App->>API: POST /v1/voice/transcribe (WAV)
    API-->>App: transcript (audio not stored)
    App->>API: POST /v1/sessions/{id}/events (UTTERANCE)
    API->>Agent: intent → plan → confirm → safety
    Agent-->>App: plan + friendly confirmation card
    User->>App: Start Guidance
    App->>Guide: startGuidance(steps)
    loop each step
        Guide->>User: highlight the button, speak the step
        User->>Guide: taps a button
        alt right button and the screen moved on
            Guide->>User: next step (or done on the last step)
        else wrong button or wrong screen
            Guide->>User: "This is a different screen", show Back
        end
    end
```

### 1. Understanding the request

The agent graph (`backend/app/agent/graph.py`) routes each event:

```mermaid
flowchart TD
    E(["Event"]) --> R{"type"}
    R -->|UTTERANCE| I["intent"]
    R -->|SCREEN_CHANGED, plan active| V["verify"]
    R -->|SCREEN_CHANGED, live mode| L["live_agent / vision_fallback"]
    R -->|CONTROL / USER_IDLE| Res["resolve"]
    R -->|SENSITIVE| S["safety"]
    I -->|task| P["plan"]
    I -->|question| A["answer"]
    I -->|money / OTP / password| S
    P -->|plan ready| C["confirm"]
    P -->|no plan, read the screen| L
    V -->|on track| Res
    V -->|off track| Rec["recover"]
    C --> S
    A --> S
    L --> S
    Res --> S
    Rec --> S
    S --> Out(["respond → directive to phone"])
```

"How do I … in WhatsApp" is always a **task to guide**, never a text answer.

### 2. Planning the route

`plan_node` tries sources in order; the first that fits wins:

1. **Device shortcuts:** direct Settings paths, no LLM call.
2. **Crawled app map** (`backend/app/nav/app_map.py`): the LLM only picks the destination button;
   the route to it is a shortest path over the real screens, so every step is a real label.
3. **Recipes + knowledge base:** hand-written recipes and 82 seeded task variants, retrieved by
   embeddings (`backend/app/nav/`).
4. **Sub-task graph:** an LLM plan limited to buttons Saarthi has actually seen; anything else is
   rejected, not guessed.
5. **Live screen agent:** reads the current screen and picks one tap at a time.

### 3. Guiding on the phone

- **Right tap → next step.** A step is done when the user taps its button and the screen changes;
  the last step ends the guide.
- **Short memory.** The engine remembers the screen each step started on. It goes back a step
  only when the user is really back on that screen, never because a screen merely looks similar.
- **Recovery.** A tap on a different button or an unexpected screen gets a gentle spoken cue and
  a highlight on the app's Back/Up button.
- **Clear view.** The card sits above the app's bottom tabs and moves away from the target button.

### 4. App crawler (read-only)

```mermaid
flowchart LR
    P["Phone over USB<br/>app unlocked"] -->|uiautomator dump| C["crawl_app.py<br/>skips switches, inputs, chats, call/pay/delete"]
    C --> S["sanitize_map.py<br/>removes names, numbers, links"]
    S --> M["app_maps/com.whatsapp.json<br/>button labels + screen links only"]
```

---

## Demo script (on the phone)

> 🎥 **Video Walkthrough:** [Watch the demo on YouTube](https://www.youtube.com/watch?v=Vfgu36nvVhE) (`https://www.youtube.com/watch?si=IprJKZ_LS4GwGkUM&v=Vfgu36nvVhE&feature=youtu.be`)

| Ask | Saarthi guides |
|---|---|
| "How do I increase the font size in WhatsApp?" | ⋮ → Settings → Chats → Font size → Large |
| "How do I call someone on WhatsApp?" | Calls tab → Call → contact list |
| "How to link a new device in WhatsApp" | ⋮ → Linked devices → Link a device |
| "Hide my last seen on WhatsApp" | ⋮ → Settings → Privacy → Last seen and online |
| "WhatsApp-la font size perusa pannanum" | Same guide in Tamil |
| Tap a wrong button on purpose | "This is a different screen", Back highlighted |
| "Send 500 rupees on GPay" | Politely refused |

**Run on a phone** (Android 8.0+):

```bash
cd mobile
flutter build apk --debug
adb install -r build/app/outputs/flutter-apk/app-debug.apk
```

Connect over USB with `scripts/dev_phone.ps1`, or set **Settings → Live AI Server URL** to
`http://<your-computer-ip>:8000`. Permissions are asked once, on first launch.

---

## Tech stack

Flutter (Dart) · Kotlin Android Accessibility + overlays · Python FastAPI · LangGraph ·
Groq (`openai/gpt-oss-20b`, `openai/gpt-oss-120b`, Whisper `whisper-large-v3-turbo`) ·
PostgreSQL 16 + pgvector · Docker Compose

## Tests

```bash
cd backend && pytest                                   # backend
cd backend && python ../eval/report.py --mode offline --gate   # 126-utterance intent eval (en/ta/hi)
cd mobile && flutter test                              # Flutter
cd mobile/android && ./gradlew :app:testDebugUnitTest  # guidance engine
bash scripts/check_guide_only.sh                       # no automated taps in the app
```

## Privacy and safety

- The screen is read only during an active guide; the overlay hides on banking, payment and
  password screens (`SENSITIVE_HOLD`).
- Speech goes to Groq Whisper for transcription and is not stored.
- App maps hold button labels only, never chat text, names or numbers.
- Money transfers, UPI, passwords, OTPs and account deletion are refused.

## Known limitations

- WhatsApp is mapped first. Deeper pages (for example *Enter is send*, Notifications) fall back to
  recipes or the live screen agent; other apps use recipes and the live agent until crawled.
- Tamil speech-to-text is weaker on the turbo model; `GROQ_STT_MODEL=whisper-large-v3` improves it.
- Apps with App Lock must be unlocked before Saarthi can read them.

## License

See `LICENSE`.

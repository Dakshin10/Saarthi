# Saarthi AI

**A patient, voice-first guide that teaches elderly and first-time smartphone users how to use their apps, in English, Tamil and Hindi.**

You tell Saarthi what you want to do ("How do I call someone on WhatsApp?"). Saarthi works out
the route through the real app, then floats a small card over the app and draws a glowing box
around the exact button to tap. When you tap the right button it moves to the next step on its
own. If you land on a wrong screen it tells you and shows you the way back.

Saarthi only **guides**. It never taps, types or changes anything for you, and it refuses money,
UPI, password and OTP tasks.

---

## Quick start (one command, no keys needed)

```bash
docker compose up --build
```

Open **http://localhost:8000**. You get the Saarthi page with live server status and a
"Try a request" box that previews the guided steps for a WhatsApp task.

- No `.env` file and no API keys are needed to start. Without a key the page shows
  **"Key not set"**, and planning requests return a clear "key not set" message.
- To turn on AI planning and speech-to-text, copy the example and add a Groq key, then start again:

  ```bash
  cp .env.example .env      # then set GROQ_API_KEY=...
  docker compose up --build
  ```

- API docs: **http://localhost:8000/docs**
- The same server also listens on port **8010** (the Android app and `scripts/dev_phone.ps1` use it).

---

## What is in this repo

| Part | Folder | What it is |
|---|---|---|
| Backend | `backend/` | FastAPI server: understands the request, plans the steps, verifies progress, speech-to-text |
| Android app | `mobile/` | Flutter UI (home, chat, onboarding, settings) + native Kotlin Accessibility service and overlay |
| App crawler | `tools/app_crawler/` | Read-only ADB crawler that records an app's real screens and buttons into an "app map" |
| Docs | `docs/` | Architecture, privacy, Play policy, guidance-engine notes |
| Evals | `eval/` | Intent-fidelity corpus and retrieval evaluations |
| Scripts | `scripts/` | Phone tunnel, recipe/seed import, secret checks, verification helpers |

---

## How it works

```
 Voice / text ──► Groq Whisper (speech-to-text)
        │
        ▼
 Intent ──► Plan ──► Confirm card in chat ──► Floating guide over the real app
                                                 │
                     every screen change ◄───────┘
                     verify step done / wrong screen / go back
```

### 1. Understanding the request (`backend/app/agent/`)

A LangGraph `StateGraph` (`agent/graph.py`) runs these nodes: `intent`, `clarify`, `answer`,
`plan`, `confirm`, `live_agent`, `vision_fallback`, `verify`, `recover`, `resolve`, `safety`,
`respond`.

- "How do I … in WhatsApp" is always treated as a **task to guide**, not a text answer.
- Money, UPI, password and OTP requests are refused by the `safety` node.

### 2. Planning the route (`backend/app/agent/nodes/plan.py`)

Plans are tried in this order. The first that fits wins:

1. **Device shortcuts**: no LLM call.
2. **App map** (`backend/app/nav/app_map.py`): a crawled map of the real app's screens. The LLM only
   picks the destination button; the route to it is computed from the map, so every step uses a
   label that really exists in the app.
3. **Task memory + navigation knowledge base**: hand-written recipes (`backend/app/recipes/`) and a
   seed of 82 task variants (`saarthi_kb_seed_v1.json`), searched with embeddings.
4. **Sub-task graph**: an LLM plan over remembered screens. Any step that does not match a real,
   seen button is rejected rather than guessed.
5. **Live screen agent**: reads the current screen and picks the next tap, one step at a time.

### 3. Guiding on the phone (`mobile/android/app/src/main/kotlin/ai/saarthi/`)

| Folder | Role |
|---|---|
| `accessibility/` | Accessibility service: reads the screen, detects taps, drives the overlay |
| `overlay/` | Floating step card, glowing highlight, arrow; keeps clear of the app's bottom tabs |
| `resolve/` | Finds the target button (label variants such as "Calls, ongoing call" → "Calls"), click attribution, path verification |
| `session/` | Guidance state machine: advance on the right tap, short memory of visited screens, wrong-screen recovery |
| `voice/` | 16 kHz recorder with silence detection, text-to-speech |
| `screen/`, `safety/`, `net/`, `bridge/` | Snapshots, banking-screen hold, backend client, Flutter bridge |

Guiding rules:

- A step is done when you tap its button and the screen changes. The last step ends the guide.
- The guide remembers the screen each step started on. It goes back to an earlier step only when
  you are really back on that screen, never because a screen merely looks similar.
- Taps on a different button are caught, and you are shown how to get back.

### 4. Voice

The phone records one sentence and stops when you pause. It sends the clip to
`POST /v1/voice/transcribe`, which forwards it to **Groq Whisper** (`whisper-large-v3-turbo`).
The audio is not stored. Saarthi speaks its reply, and if the reply is a question it listens
for your answer.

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

## Tests

```bash
# backend
cd backend && pytest

# Flutter
cd mobile && flutter test

# Kotlin (guidance engine)
cd mobile/android && ./gradlew :app:testDebugUnitTest
```

---

## Privacy and safety

- Screens are read only during a guide, and never on banking or payment screens.
- Speech audio goes to Groq for transcription and is not stored by Saarthi.
- App maps store button labels only, never chat text, names or numbers.
- Saarthi never acts for the user. Payment, UPI, password and OTP tasks are refused.

More: `docs/PRIVACY.md`, `docs/PLAY_POLICY.md`, `docs/ARCHITECTURE.md`.

## License

See `LICENSE`.

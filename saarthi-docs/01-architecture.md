# 01 — System Architecture

## 1. Design principles

| # | Principle | What it means in practice |
|---|---|---|
| P1 | Voice-first, eyes-optional | Every instruction is spoken **and** captioned. Every control has a voice equivalent. |
| P2 | Guide, don't drive | MVP: Saarthi highlights, the user taps. Assisted actions are narrow, deterministic, confirmed. |
| P3 | Perceive locally, reason remotely, act locally | Screen reading, redaction, matching and overlays run on the phone. The backend only gets compact, redacted JSON. |
| P4 | Deterministic first, LLM when needed | On-device matcher handles routine steps. Gemini handles ambiguity, recovery and explanations. |
| P5 | Verify every step | After each screen change, check the real screen against the step's expected outcome before speaking again. |
| P6 | Never fabricate | A directive can only reference an element that exists in the current snapshot. |
| P7 | Minimize data | Read the screen only during an active session, only for allow-listed apps, and never on sensitive screens. |
| P8 | One thing at a time | One instruction per turn, short, with a positional cue ("top right", "three dots"). |

---

## 2. System overview

```mermaid
flowchart LR
  subgraph Phone["Android phone"]
    subgraph Flutter["Flutter app (Saarthi's own screens)"]
      F1[Home + big mic]
      F2[Onboarding + permissions]
      F3[Settings + history]
    end
    subgraph Native["Kotlin native core"]
      A1[SaarthiAccessibilityService]
      A2[ScreenNormalizer + Redactor]
      A3[StepResolver - local matcher]
      A4[OverlayManager: highlight, card, mic bubble]
      V1[VoiceController: AudioRecord + VAD]
      V2[WisprStreamer - WebSocket]
      V3[TtsSpeaker]
      S1[SessionCoordinator]
    end
    Flutter <-- MethodChannel / EventChannel --> S1
  end

  subgraph Cloud["Saarthi backend"]
    B1[FastAPI]
    B2[LangGraph agent]
    B3[(Postgres: prefs, sessions, checkpoints)]
    B4[(Recipes / knowledge: JSON or Qdrant)]
  end

  W[Wispr Flow Voice Interface API]
  G[Gemini API]

  V2 -- 16 kHz PCM audio, client JWT --> W
  W -- transcript --> V2
  S1 -- text + redacted screen JSON --> B1
  B1 -- mint short-lived Wispr JWT --> W
  B1 --> B2 --> G
  B2 --> B3
  B2 --> B4
  B1 -- step directive --> S1
```

**Key data-flow rules**

- Audio goes **phone → Wispr** directly, authenticated with a short-lived client JWT. It never touches our backend.
- The org-level Wispr API key lives only on the backend, which uses it to mint and revoke client tokens.
- The backend receives transcript text, task state and a **redacted, compact** element list. No raw screenshots by default.
- Gemini is called only from the backend. No Gemini key on the device.

---

## 3. Why the in-app guidance UI must be native

The mock-up shows step cards and highlights drawn **on top of WhatsApp and the launcher**. At that moment the Flutter activity is in the background, so Flutter can't draw there.

| Surface | Owner | Window type |
|---|---|---|
| Saarthi home, onboarding, settings, history | Flutter | Normal activity |
| Floating mic bubble (visible over other apps during a session) | Kotlin | `TYPE_ACCESSIBILITY_OVERLAY` |
| Step card ("Step 2 of 4 — tap the three dots") | Kotlin (Jetpack Compose in an overlay) | `TYPE_ACCESSIBILITY_OVERLAY`, touchable |
| Highlight ring + arrow | Kotlin (Canvas) | `TYPE_ACCESSIBILITY_OVERLAY`, `FLAG_NOT_TOUCHABLE` |

Using `TYPE_ACCESSIBILITY_OVERLAY` from the enabled AccessibilityService means no separate "draw over other apps" permission is needed. That's one fewer scary prompt for an elderly user.

---

## 4. Component responsibilities

| Component | Layer | Responsibility |
|---|---|---|
| Flutter UI | App | Home, onboarding, permission walkthrough, preferences, history, in-app conversation view |
| SessionCoordinator | Native | Owns the device-side session state machine; bridges Flutter ↔ native ↔ backend |
| SaarthiAccessibilityService | Native | Receives window/content events, exposes the node tree, hosts overlays, takes screenshots (API 30+) |
| ScreenNormalizer | Native | Walks the tree, filters, assigns snapshot-scoped IDs, computes screen signature |
| Redactor | Native | Removes OTPs, phone numbers, card/UPI/account-like strings, password fields; flags sensitive screens |
| StepResolver | Native | Fast-path matcher: scores nodes against `target_spec`; decides "resolved", "ambiguous", "not found" |
| OverlayManager | Native | Draws highlight, places step card, runs mic bubble, re-anchors on scroll |
| VoiceController | Native | Mic capture, VAD endpointing, earcons, half-duplex turn-taking |
| WisprStreamer | Native | WebSocket session with Wispr: auth, append packets, commit, parse result |
| TtsSpeaker | Native | Android TextToSpeech, Tamil/English voices, rate, audio focus, replay cache |
| FastAPI | Backend | Device registration, Wispr token minting, session events, preferences, rate limits |
| LangGraph agent | Backend | Intent, planning, resolution, safety, verification, response generation |
| Recipes store | Backend | Curated task recipes per app (and version), used as planning priors |
| Postgres | Backend | Preferences, session metadata, LangGraph checkpoints, usage counters |

---

## 5. The guidance loop

```mermaid
sequenceDiagram
  participant U as User
  participant N as Native core
  participant W as Wispr Flow
  participant B as Backend agent
  participant G as Gemini

  U->>N: Tap mic, speak "WhatsApp-la font size perusa maathanum"
  N->>W: Stream PCM packets (client JWT)
  N->>N: VAD detects end of speech
  N->>W: commit
  W-->>N: final transcript
  N->>N: Local control grammar? (no)
  N->>N: Snapshot + redact current screen
  N->>B: event UTTERANCE {transcript, screen}
  B->>G: Plan (structured output)
  G-->>B: plan with target_specs
  B-->>N: directive CONFIRM_INTENT "WhatsApp text-a perusa pannanum, sariya?"
  N->>U: Speak + caption
  U->>N: "Aama"
  N->>N: Local grammar → YES
  N->>N: StepResolver step 1 (fast path)
  N->>U: Highlight + speak step 1
  U->>N: Taps the control
  N->>N: Screen changed → verify postcondition locally
  alt verified and next step resolvable locally
    N->>U: Highlight + speak step 2
  else ambiguous or unexpected screen
    N->>B: event SCREEN_CHANGED {screen, step}
    B->>G: Resolve / recover
    B-->>N: directive
  end
  N->>U: "Font size is now Large. Is it easier to read?"
```

---

## 6. Fast path vs slow path

Each plan step contains a `target_spec`, which is a description of what to look for, not a coordinate:

```json
{
  "step_id": "s2",
  "instruction_key": "tap_overflow_menu",
  "target_spec": {
    "labels": ["More options", "Menu", "மேலும் விருப்பங்கள்"],
    "view_id_hints": ["menuitem_overflow", "overflow"],
    "roles": ["button", "image_button"],
    "region_hint": "top_right",
    "package": "com.whatsapp"
  },
  "expected_after": {
    "any_of_labels": ["Settings", "Linked devices", "New group"],
    "package": "com.whatsapp"
  }
}
```

**On-device scoring (StepResolver)**

| Signal | Weight |
|---|---|
| Exact match on text or contentDescription (case/whitespace-normalized) | 0.45 |
| Fuzzy match (token ratio ≥ 0.85) | 0.30 |
| viewIdResourceName contains a hint | 0.25 |
| Role matches | 0.10 |
| Bounds fall in `region_hint` | 0.10 |
| Node is clickable or has a clickable ancestor | 0.10 |
| Node is visible to user | required |

**Decision rule**

- Best score ≥ 0.6 **and** the gap to the second-best is ≥ 0.15 → **resolved locally**. Highlight and speak a pre-generated instruction (the plan includes `speech_text` per step).
- Otherwise → **slow path**: send the snapshot to the backend for Gemini resolution.
- Unexpected package, unexpected dialog, or a postcondition failure → slow path with `reason: "unexpected_screen"`.

Expected effect on the WhatsApp font-size flow: 1 Gemini call for the plan, 0–1 for resolution, instead of one per step. That cuts latency, cost and the number of moments where an LLM can be wrong.

---

## 7. Session state machine (device side)

```mermaid
stateDiagram-v2
  [*] --> Idle
  Idle --> Listening: tap mic
  Listening --> Transcribing: VAD end / tap again
  Listening --> Idle: no speech (timeout) after reprompt
  Transcribing --> Understanding: transcript ok
  Transcribing --> Listening: empty / unclear → "Please say it again"
  Understanding --> ConfirmingIntent: multi-step task
  Understanding --> Answering: question / explain-screen
  ConfirmingIntent --> Guiding: yes
  ConfirmingIntent --> Listening: no / correction
  Guiding --> WaitingForUser: instruction spoken + highlight shown
  WaitingForUser --> Verifying: screen changed
  WaitingForUser --> Guiding: idle reprompt / repeat
  Verifying --> Guiding: next step
  Verifying --> Recovering: wrong screen
  Recovering --> Guiding: recovery instruction
  Verifying --> Done: completion check passed
  Guiding --> SensitiveHold: password / OTP / payment / secure window
  SensitiveHold --> Guiding: user leaves sensitive screen
  Guiding --> Paused: call / screen off / user says stop-for-now
  Paused --> Guiding: resume
  Answering --> Idle
  Done --> Idle
```

---

## 8. Final technology stack

| Layer | Choice | Notes |
|---|---|---|
| App UI | Flutter + Dart | Saarthi's own screens only |
| Native core | Kotlin, Jetpack Compose (overlays), Coroutines, OkHttp (WebSocket) | All cross-app behaviour |
| Bridge | Flutter MethodChannel (commands) + EventChannel (session events stream) | Typed via Pigeon to avoid hand-written channel bugs |
| Speech-to-text | **Wispr Flow Voice Interface API** (client WebSocket) | Primary. Fallbacks: Wispr REST → Android `SpeechRecognizer` |
| VAD | Silero VAD (ONNX Runtime Mobile) or WebRTC VAD | Local end-of-speech detection |
| Text-to-speech | Android `TextToSpeech` (ta-IN, en-IN) | Optional cloud TTS if device Tamil voice is missing or poor |
| Screen understanding | AccessibilityService tree; `takeScreenshot()` (API 30+) for fallback | ML Kit OCR for Latin-script UIs; Gemini vision for Tamil-script UIs (opt-in) |
| Reasoning | Gemini, Flash-tier for loop calls, structured JSON output | Check current model IDs and pricing before locking |
| Orchestration | Python 3.12, FastAPI, LangGraph, Pydantic v2 | LangGraph Postgres checkpointer for session state |
| Knowledge | JSON recipe files in repo (MVP) → Qdrant (later) | Recipes are curated, versioned per app |
| Database | Postgres (Supabase/Neon/Cloud SQL) | Small footprint |
| Hosting | Cloud Run or similar, region close to users (e.g. Mumbai) | Keep Gemini and backend in nearby regions |
| Observability | Structured logs + OpenTelemetry traces; Sentry/Crashlytics on device | No transcripts or screen text in logs |

---

## 9. Latency budget (targets to measure against)

| Segment | Target | How |
|---|---|---|
| Tap mic → listening earcon | < 150 ms | WebSocket opened and authenticated when the bubble appears; warm-up at session start |
| End of speech detected | 1.2–1.5 s of silence | Configurable; elderly speakers pause longer |
| Commit → final transcript | < 1.5 s (measure on Day 0) | Packets streamed during speech, not after |
| Local step resolution | < 100 ms | On-device matcher |
| Backend slow path (Gemini) | < 2.0 s p50, < 4 s p95 | Flash-tier model, compact screen JSON, structured output |
| Instruction → TTS audio start | < 300 ms | Pre-warmed TTS engine |
| Screen change → next instruction (fast path) | < 700 ms | 300 ms debounce + match + TTS |

If the slow path exceeds 1.5 s, speak a short filler ("Oru nimisham…" / "One moment…") so the silence doesn't feel like a crash.

---

## 10. Repository layout

```
saarthi-ai/
├── mobile/
│   ├── lib/                         # Flutter
│   │   ├── main.dart
│   │   ├── core/ (theme, l10n, networking, pigeon generated)
│   │   ├── features/
│   │   │   ├── onboarding/          # permission walkthrough, TTS voice check
│   │   │   ├── home/
│   │   │   ├── conversation/
│   │   │   ├── history/
│   │   │   └── preferences/
│   │   └── platform/saarthi_api.dart   # Pigeon-generated bridge
│   ├── pigeons/saarthi.dart          # bridge contract source
│   └── android/app/src/main/kotlin/ai/saarthi/
│       ├── accessibility/  SaarthiAccessibilityService.kt, EventDebouncer.kt
│       ├── screen/         ScreenNormalizer.kt, ScreenSignature.kt, Redactor.kt
│       ├── resolve/        StepResolver.kt, TargetSpec.kt
│       ├── overlay/        OverlayManager.kt, HighlightView.kt, StepCard.kt, MicBubble.kt
│       ├── voice/          VoiceController.kt, Vad.kt, Packetizer.kt, WisprStreamer.kt,
│       │                   FallbackRecognizer.kt, TtsSpeaker.kt, ControlGrammar.kt
│       ├── session/        SessionCoordinator.kt, SessionState.kt
│       ├── net/            BackendClient.kt, TokenStore.kt
│       └── bridge/         SaarthiHostApiImpl.kt
├── backend/
│   ├── app/
│   │   ├── main.py
│   │   ├── api/v1/ (devices.py, voice.py, sessions.py, preferences.py)
│   │   ├── agent/ (graph.py, state.py, nodes/, prompts/, schemas.py)
│   │   ├── integrations/ (wispr.py, gemini.py)
│   │   ├── safety/ (policy.py, risk.py)
│   │   ├── recipes/ (loader.py, whatsapp/*.json, settings/*.json)
│   │   ├── db/ (models.py, migrations/)
│   │   └── core/ (config.py, ratelimit.py, logging.py)
│   └── tests/ (contract/, agent_eval/, fixtures/screens/*.json)
├── eval/
│   ├── speech/ (utterances.csv, run_wispr_eval.py)
│   └── screens/ (captured snapshots for regression)
├── docs/   ← this folder
└── docker-compose.yml
```

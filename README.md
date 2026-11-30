# Saarthi AI — On-Screen Android Navigation Guide

> **Voice-first, multilingual Android companion that empowers elderly and non-tech-savvy users to master smartphone apps.**  
> Saarthi listens in **English, Tamil, and Hindi**, reads live screen semantics via Android Accessibility, highlights the exact button to tap with an interactive spotlight and flight cursor, and guides users step-by-step — **without ever taking control away from the user**.

[![Python 3.12](https://img.shields.io/badge/Python-3.12-blue.svg)](https://www.python.org/)
[![FastAPI](https://img.shields.io/badge/FastAPI-0.115+-009688.svg)](https://fastapi.tiangolo.com)
[![LangGraph](https://img.shields.io/badge/LangGraph-StateGraph-orange.svg)](https://langchain-ai.github.io/langgraph/)
[![Kotlin](https://img.shields.io/badge/Kotlin-1.9+-7F52FF.svg)](https://kotlinlang.org/)
[![Flutter](https://img.shields.io/badge/Flutter-3.x-02569B.svg)](https://flutter.dev/)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16%20%2B%20pgvector-336791.svg)](https://github.com/pgvector/pgvector)
[![Compliance](https://img.shields.io/badge/Google%20Play%20Policy-100%25%20Guide--Only-success.svg)](https://support.google.com/googleplay/android-developer/answer/12253906)

---

## Table of Contents

- [1. Executive Summary & Problem Statement](#1-executive-summary--problem-statement)
- [2. Core Design Philosophy & Non-Negotiable Invariants](#2-core-design-philosophy--non-negotiable-invariants)
- [3. End-to-End System Architecture](#3-end-to-end-system-architecture)
- [4. The Life of a Query (Workflow & Sequence)](#4-the-life-of-a-query-workflow--sequence)
- [5. Deep-Dive: Core Technical Subsystems](#5-deep-dive-core-technical-subsystems)
  - [5.1 On-Device Screen Perception & Target Resolution (`StepResolver.kt`)](#51-on-device-screen-perception--target-resolution-stepresolverkt)
  - [5.2 Dual-Window Floating Accessibility Overlay Engine](#52-dual-window-floating-accessibility-overlay-engine)
  - [5.3 Wrong-Screen Recovery & Backtracking State Machine](#53-wrong-screen-recovery--backtracking-state-machine)
  - [5.4 Multi-Turn Conversational Reasoning & Voice Interruption](#54-multi-turn-conversational-reasoning--voice-interruption)
  - [5.5 Backend Agent Engine (LangGraph State Graph)](#55-backend-agent-engine-langgraph-state-graph)
  - [5.6 Hybrid Vector & Keyword Retrieval (pgvector + BM25)](#56-hybrid-vector--keyword-retrieval-pgvector--bm25)
- [6. Technology Stack Matrix](#6-technology-stack-matrix)
- [7. Repository Structure](#7-repository-structure)
- [8. Installation & Setup Guide](#8-installation--setup-guide)
  - [8.1 Prerequisites](#81-prerequisites)
  - [8.2 Environment Configuration](#82-environment-configuration)
  - [8.3 Backend Deployment (Docker Compose or Native)](#83-backend-deployment-docker-compose-or-native)
  - [8.4 Physical Android Phone Setup (USB + ADB Reverse)](#84-physical-android-phone-setup-usb--adb-reverse)
  - [8.5 Building & Launching the Mobile App](#85-building--launching-the-mobile-app)
- [9. Testing & Quality Verification](#9-testing--quality-verification)
- [10. Troubleshooting & FAQ](#10-troubleshooting--faq)

---

## 1. Executive Summary & Problem Statement

Hundreds of millions of first-time smartphone users, elders, and regional-language speakers struggle daily with modern mobile user interfaces. App settings, menu overflows, system permissions, and e-commerce checkouts are frequently restructured, visually dense, and laden with English jargon.

Traditional autonomous mobile agents attempt to "solve" this by driving the phone on the user's behalf (tapping, scrolling, typing). This approach suffers from critical flaws:
1. **Security & Regulatory Bans:** As of 2026, Google Play's Accessibility API policies strictly prohibit apps from autonomously executing actions, gestures, or taps on third-party apps.
2. **Fragility & Blind Spots:** Autonomous agents break on dynamic popups, webviews, and `FLAG_SECURE` banking screens.
3. **Disempowerment:** When an AI takes over the screen, users do not learn how to use their device, fostering anxiety and dependency.

### The Saarthi Paradigm: "Guide, Don't Drive"
Saarthi redefines mobile assistance into a **co-pilot learning experience**:
- Saarthi **observes** the live accessibility tree locally.
- Saarthi **plans** the optimal navigation route using cached app navigation graphs and cloud LLMs.
- Saarthi **visually spotlights** the exact control using a floating native overlay (scrim, glowing gold box, flight cursor, tether curve, and spoken audio).
- **The user performs every single tap.**

```
┌─────────────────────────────────────────────────────────────────────────────┐
│                          THE SAARTHI GUARANTEE                              │
│                                                                             │
│   Perceive Locally   ──►   Reason Remotely   ──►   Guide on Device          │
│   (Redacted Node Tree)     (LangGraph + RRF)       (Spotlight + Flight Path) │
│                                                                             │
│                     THE USER REMAINS IN FULL CONTROL                        │
└─────────────────────────────────────────────────────────────────────────────┘
```

---

## 2. Core Design Philosophy & Non-Negotiable Invariants

Saarthi enforces strict privacy, safety, and regulatory boundaries across every module:

| Invariant | Name | Policy Enforcement |
|:---:|:---|:---|
| **G1** | **Strict Guide-Mode Only** | Saarthi **never** calls `AccessibilityNodeInfo.performAction(ACTION_CLICK)` or `dispatchGesture()` on third-party apps. Zero autonomous taps. 100% compliant with 2026 Google Play Accessibility Policies. |
| **G2** | **On-Device PII Redaction** | Sensitive user data **never leaves the phone**. Passwords (`node.isPassword`), OTPs, 10-digit Indian mobile numbers, Aadhaar numbers, UPI IDs, credit card numbers, bank account numbers, and email addresses are masked by `Redactor.kt` before network serialization. |
| **G3** | **Zero Coordinate Hallucinations** | The backend and LLM **never emit raw pixel coordinates** (e.g., `[x=420, y=890]`). Guidance directives only reference semantic target descriptions (`view_id`, `text`, `desc`, `role`). Actual bounding boxes are resolved deterministically on-device by `StepResolver.kt`. |
| **G4** | **FLAG_SECURE & Sensitive Screen Hold** | On payment PIN screens, banking apps, or windows flagged with `FLAG_SECURE`, overlays retract instantly, screen snapshotting halts, and Saarthi switches to voice-only safety advisory mode (`SensitiveScreenDetector.kt`). |
| **G5** | **Zero Ephemeral Audio Retention** | Audio captured via Wispr Flow (16 kHz PCM) streams through short-lived backend-minted JWTs. Raw voice never touches Saarthi's database. |
| **G6** | **Prominent Disclosure & Consent** | Before activating the AccessibilityService, users are presented with a clear, localized disclosure detailing what is read, why, and how redaction guarantees privacy. |

---

## 3. End-to-End System Architecture

Saarthi is split into three tightly integrated layers:
1. **Mobile Client (Flutter UI + Android Kotlin Core):** Runs on the device. Hosts the chat interface and the background native Accessibility Service with dual overlay windows.
2. **Cloud Backend (FastAPI + LangGraph):** Asynchronous event-driven orchestrator managing conversational context, multi-turn state, and planning graphs.
3. **Storage & Model Services (PostgreSQL + pgvector + Groq):** Vector-enabled navigation graph database and low-latency LLM inference.

```mermaid
flowchart TB
    subgraph Client["Android Device (Mobile Client)"]
        direction TB
        subgraph FlutterLayer["Flutter User App (ai.saarthi)"]
            UI[Chat Screen & Home UI<br/>Material 3: Terracotta / Amber]
            LangSwitch[Language Switcher<br/>English / Tamil / Hindi]
            Chips[ActionChips<br/>Disambiguation & Recovery]
            BridgeAPI[SaarthiBackendApi<br/>Auto-probe: 8010/8000/10.0.2.2]
        end

        subgraph KotlinLayer["Native Accessibility Core (Kotlin)"]
            A11y[SaarthiAccessibilityService<br/>canRetrieveWindowContent=true]
            Redact[Redactor & Normalizer<br/>Regex PII Masking & Scan Capping]
            Resolver[StepResolver<br/>8-Tier Semantic Matching Engine]
            Navigator[GuidanceStepNavigator<br/>State Machine & Anomaly Diagnosis]
            
            subgraph OverlayEngine["Dual-Window Overlay Manager"]
                CanvasWin["Window 1: HighlightCanvasView<br/>(TYPE_ACCESSIBILITY_OVERLAY, Passthrough)<br/>Spotlight Box • Flight Cursor • Comet Trail"]
                CardWin["Window 2: StepCardView<br/>(TYPE_ACCESSIBILITY_OVERLAY, Touchable)<br/>Step Instructions • Waveform • Controls"]
            end

            VoiceEngine[VoiceController & VAD<br/>Barge-In Interruption • Wispr STT • Neural TTS]
            NetClient[SessionStreamClient<br/>Bidirectional WebSocket & Event Sequencer]
        end

        FlutterLayer <-->|Pigeon MethodChannel| KotlinLayer
    end

    subgraph Backend["Cloud Orchestrator (FastAPI + LangGraph)"]
        direction TB
        Router[WebSocket & REST Endpoints<br/>/v1/sessions/events • /v1/voice/utterance]
        
        subgraph AgentGraph["LangGraph StateGraph"]
            IntentNode[intent_node<br/>Context Merge & Intent Routing]
            PlanNode[plan_node<br/>Recipe Match & Structured Planning]
            GroundNode[grounded_plan_node<br/>Element Semantics & Verifiable Anchors]
            VerifyNode[verify_node<br/>Postcondition & State Evaluation]
            RecoverNode[recover_node<br/>Wrong-Screen Diagnosis & Backtracking]
            RespondNode[respond_node<br/>Multilingual Speech & Captions]
            SafetyNode[safety_node<br/>ScamGuard & Risk Tier Gates]
        end

        Router <--> AgentGraph
    end

    subgraph Storage["Data & Intelligence Layer"]
        DB[(PostgreSQL 16 + pgvector<br/>nav_destinations • nav_edges • sessions)]
        HybridSearch[Hybrid Search Engine<br/>BM25 + pg_trgm Trigram + Cosine Vector + RRF]
        GroqLLM[Groq Inference API<br/>Llama 3.3 70B & Llama 3.1 8B]
        WisprAPI[Wispr Flow STT API<br/>16 kHz Streaming Speech-to-Text]
    end

    NetClient <-->|WebSocket Events: SCREEN_CHANGED, TAP| Router
    BridgeAPI <-->|REST HTTP: /v1/voice/utterance| Router
    Backend <--> HybridSearch <--> DB
    AgentGraph <--> GroqLLM
    VoiceEngine <-->|Direct Audio Stream| WisprAPI
```

---

## 4. The Life of a Query (Workflow & Sequence)

Below is the step-by-step lifecycle of a user request — from voice query to target spotlighting and wrong-screen recovery:

```mermaid
sequenceDiagram
    autonumber
    actor User
    participant Flutter as Flutter App
    participant Voice as VoiceController
    participant A11y as SaarthiA11yService
    participant Resolver as StepResolver
    participant Overlay as OverlayManager
    participant Backend as FastAPI / LangGraph
    participant PG as PostgreSQL / pgvector

    User->>Voice: "How to increase font size in WhatsApp?"
    Note over Voice: VAD triggers. Instant barge-in cancels active TTS.
    Voice->>Flutter: Transcribed utterance text
    Flutter->>Backend: POST /v1/voice/utterance (Text + Language: en/ta/hi)
    
    Backend->>Backend: intent_node: Classify intent & target app (WhatsApp)
    Backend->>PG: Hybrid Search (BM25 + pgvector RRF k=60)
    PG-->>Backend: Matched Navigation Recipe (font_size_v2.json)
    Backend->>Backend: plan_node: Generate multi-step GroundedPlan
    Backend-->>Flutter: Return GuidancePlan (3 steps, TTS speech, ActionChips)
    
    Flutter->>A11y: Start guidance session (Plan + Target App)
    A11y->>A11y: Launch target package (com.whatsapp)
    Note over A11y: Debounce 250ms on TYPE_WINDOW_STATE_CHANGED
    
    A11y->>Resolver: Match Step 1: "More options" (three dots)
    Resolver->>Resolver: 8-Tier Score (Exact viewId / Desc / Word Boundary)
    Resolver-->>A11y: Resolved Target: Bounds [960, 80, 1080, 180]
    
    A11y->>Overlay: Render Spotlight + Flight Cursor
    Overlay->>User: Draws 4dp Gold Pulse, Flight Path, and Spoken Card
    
    User->>A11y: User taps the three dots (User Action)
    Note over A11y: Step complete! Advance to Step 2 ("Settings").
    
    alt User accidentally taps wrong element ("New Group")
        A11y->>A11y: Screen changed to unexpected state
        A11y->>A11y: diagnoseWrongScreen() -> WrongSubScreen
        A11y->>Resolver: resolveBackTarget() -> Locate Back Arrow
        A11y->>Overlay: Spotlight Back Button + Show "[← Go Back]" Chip
        Overlay->>User: "We went to the wrong screen. Tap Back to return."
        User->>A11y: User taps Back Arrow
        A11y->>A11y: findBacktrackIndex() re-anchors to Step 2.
    end
    
    A11y->>Overlay: Guide Step 2 ("Settings") -> Step 3 ("Chats") -> Done!
    Overlay->>User: "Font size updated successfully!"
```

---

## 5. Deep-Dive: Core Technical Subsystems

### 5.1 On-Device Screen Perception & Target Resolution (`StepResolver.kt`)

Rather than relying on volatile vision models or slow server round-trips for every UI frame, Saarthi features a deterministic, high-speed on-device scoring engine:

- **600-Node Inspection Cap:** Caps the depth-first walk of `AccessibilityNodeInfo` to 600 nodes, sorting interactive elements first to maintain 60 FPS performance.
- **Multi-Window Resolver (`resolveRoot`):** Gathers active application windows plus floating popups and dialogs while ignoring system navigation bars and background keyboards.
- **8-Tier Hierarchical Scoring Matrix:**

| Tier | Priority | Strategy | Description |
|:---:|:---|:---|:---|
| **1** | `1.00` | Exact Resource ID | Matches `node.viewIdResourceName` against `target_spec.resource_id`. |
| **2** | `0.90` | Exact Text / Content Description | Exact case-insensitive match on `text` or `contentDescription`. |
| **3** | `0.85` | Actionable View ID Guard | Rejects non-interactive layout containers (`ViewGroup`, `LinearLayout`); accepts interactive classes or clickable views. |
| **4** | `0.75` | Unicode NFKC & Regex Boundaries | Normalizes Indic diacritics via NFKC; strips punctuation; enforces unicode word boundaries (`(?<!\p{L})word(?!\p{L})`). |
| **5** | `0.65` | Tokenized Substring Match | Substring search across primary labels. |
| **6** | `0.55` | Levenshtein Edit Distance | Fuzzy matching with similarity ratio threshold $\ge 0.80$ to handle OCR or localization typos. |
| **7** | `0.45` | Fallback Semantic Roles | Dynamic discovery via `resolveBackTarget()` (`Back`, `Up`, `Navigate Up`, `Close`) or `resolveDialogDismissTarget()` (`OK`, `Cancel`, `Dismiss`). |
| **8** | Tie-break | Spatial Minimization | Prefers elements matching quadrant priors (`top_right`, `bottom_bar`) and smaller surface areas. |

---

### 5.2 Dual-Window Floating Accessibility Overlay Engine

To provide visual cues without interfering with touch events on third-party applications, Saarthi uses a native two-window overlay architecture (`OverlayManager.kt`):

```
┌─────────────────────────────────────────────────────────────────────────────┐
│ Android Display (1080 x 2400)                                               │
│                                                                             │
│  ┌───────────────────────────────────────────────────────────────────────┐  │
│  │ Window 1: HighlightCanvasView (TYPE_ACCESSIBILITY_OVERLAY)            │  │
│  │ Flags: FLAG_NOT_TOUCHABLE | FLAG_LAYOUT_IN_SCREEN                     │  │
│  │                                                                       │  │
│  │   • Semi-transparent dark scrim overlay                               │  │
│  │   • 4dp Pulsing Amber/Gold spotlight box around target button         │  │
│  │   • Animated flight cursor flying towards the target                  │  │
│  │   • Particle comet trail following cursor vector                      │  │
│  │   • Cubic Bezier tether line connecting card to target                │  │
│  └───────────────────────────────────────────────────────────────────────┘  │
│                                                                             │
│  ┌───────────────────────────────────────────────────────────────────────┐  │
│  │ Window 2: StepCardView (TYPE_ACCESSIBILITY_OVERLAY)                   │  │
│  │ Flags: FLAG_NOT_FOCUSABLE | FLAG_LAYOUT_IN_SCREEN (Touchable)         │  │
│  │                                                                       │  │
│  │   • Localized instruction title ("Step 1 of 3: Tap More Options")     │  │
│  │   • Animated audio waveform indicator showing speech output           │  │
│  │   • Action buttons: [Got It]  [← Go Back]  [Cancel]                   │  │
│  │   • CardPlacement: Automatic keyboard avoidance via TYPE_INPUT_METHOD │  │
│  └───────────────────────────────────────────────────────────────────────┘  │
│                                                                             │
└─────────────────────────────────────────────────────────────────────────────┘
```

- **Instant Highlight Purge:** Highlights clear within 1 frame upon detecting screen transitions, preventing ghost spotlights on shifting UIs.
- **Keyboard-Aware Repositioning (`CardPlacement.kt`):** Detects IME windows dynamically and repositions the Step Card above the soft keyboard.

---

### 5.3 Wrong-Screen Recovery & Backtracking State Machine

Real-world users often tap the wrong button, trigger system popups, or accidentally hit Back. Saarthi's `GuidanceStepNavigator.kt` actively diagnoses deviations:

```mermaid
stateDiagram-v2
    [*] --> EvaluatingScreen
    EvaluatingScreen --> OnTrack: Target found & matches step
    EvaluatingScreen --> BacktrackedToStep: User pressed Back (prior step matches)
    EvaluatingScreen --> UnexpectedDialog: System/permission dialog appeared
    EvaluatingScreen --> LeftTargetApp: User switched apps
    EvaluatingScreen --> WrongSubScreen: Unrecognized screen state

    OnTrack --> AdvancingStep: User taps target
    BacktrackedToStep --> ReAnchorStep: Step index resets to prior step
    UnexpectedDialog --> DismissDialog: Spotlight [Dismiss / OK / Allow]
    LeftTargetApp --> PromptAppSwitch: Show "[Open <App>]" recovery chip
    WrongSubScreen --> RecoverBack: Spotlight on-screen Back button (←)
```

- **`diagnoseWrongScreen()`:**
  - `OnTrack`: Normal flow. Target found.
  - `BacktrackedToStep(targetIndex)`: Re-syncs step progress when a menu closes or the user backtracks.
  - `LeftTargetApp(currentPackage)`: Generates an immediate `[Open <App>]` chip to return the user to the target app.
  - `UnexpectedDialog(title, buttons)`: Identifies system popups and spotlights the dismiss button.
  - `WrongSubScreen(currentHeader, expectedHeader)`: Compares screen titles; spotlights the on-screen Back button (`←`) and displays localized recovery guidance:
    - *English:* "Wrong screen detected. Tap Back to return to WhatsApp."
    - *Tamil:* "தவறான திரை. வாட்ஸ்அப் செல்ல பின்செல் பொத்தானை அழுத்தவும்."
    - *Hindi:* "गलत स्क्रीन खुली है। वापस जाने के लिए बैक बटन दबाएं।"

---

### 5.4 Multi-Turn Conversational Reasoning & Voice Interruption

- **Voice Barge-In (Instant Interruption):** When `VoiceController` detects speech (`setVoiceUiState(LISTENING)`), any active TTS playback is cancelled within 15ms.
- **Contextual Intent Merging:** Handles multi-turn conversational follow-ups seamlessly in `intent.py`:
  - *Turn 1:* User says: *"Increase font size"* (Goal identified, Target App unknown).
  - *Turn 2:* Saarthi asks: *"Which app?"* -> User replies: *"WhatsApp"*.
  - *State Engine:* Automatically merges into `goal="increase font size"`, `target_app="WhatsApp"`.
- **Category Disambiguation ActionChips:** When user queries are ambiguous (e.g., *"Order food"* or *"Book a cab"*), the backend returns category chips:
  - *"Order food"* -> Emits `[Swiggy]`, `[Zomato]` chips.
  - *"Book a cab"* -> Emits `[Uber]`, `[Ola]`, `[Rapido]` chips.
- **Implicit App Alias Mapping:** Intelligently maps informal user tasks to target system applications:
  - *"Take a selfie"* -> `Camera` (`com.google.android.GoogleCamera`)
  - *"Set an alarm for 7 AM"* -> `Clock` (`com.google.android.deskclock`)
  - *"Check directions home"* -> `Google Maps` (`com.google.android.apps.maps`)

---

### 5.5 Backend Agent Engine (LangGraph State Graph)

The backend is built as an asynchronous directed acyclic graph (DAG) using **LangGraph**:

```mermaid
flowchart LR
    Start([Event In]) --> Route{Route Event}
    Route -->|UTTERANCE| Intent[intent_node]
    Route -->|SCREEN_CHANGED| Verify[verify_node]
    Route -->|RECOVER| Recover[recover_node]

    Intent --> CheckAmbiguity{App & Goal Clear?}
    CheckAmbiguity -->|Yes| Plan[plan_node]
    CheckAmbiguity -->|No / Category| Respond[respond_node]

    Plan --> Ground[grounded_plan_node]
    Ground --> Safety[safety_node]
    
    Verify -->|Passed| NextStep[Advance / Complete]
    Verify -->|Failed| Recover
    Recover --> Safety
    
    Safety --> Respond
    Respond --> End([Emit Directive])
```

- **`intent_node`:** Extracts app, action, goal, and extracts parameters.
- **`plan_node`:** Generates structured step recipes using cached knowledge base templates or queries Groq LLMs.
- **`grounded_plan_node`:** Verifies each step against grounded screen semantics.
- **`verify_node`:** Checks screen signatures and postconditions after each user tap.
- **`recover_node`:** Formulates recovery directives targeting on-screen Back arrows and dismiss buttons.
- **`safety_node`:** Intercepts risky requests (fund transfers, data deletion) and routes them through confirmation holds.

---

### 5.6 Hybrid Vector & Keyword Retrieval (pgvector + BM25)

To retrieve navigation recipes and app destinations in sub-50 milliseconds, Saarthi uses a hybrid multi-modal search engine combining:
1. **Dense Vector Search:** Cosine distance on 384-dimensional sentence embeddings using `pgvector`.
2. **Sparse Keyword Search:** BM25 scoring with domain stopword filtering (`search.py`) to prevent false-positive matches on filler words.
3. **Trigram Character Matching:** PostgreSQL `pg_trgm` similarity to accommodate typos and OCR errors.
4. **Reciprocal Rank Fusion (RRF):** Combines rank positions ($k=60$) across all three retrievers for high precision:

$$RRF\_Score(d) = \sum_{m \in \{bm25, trigram, vector\}} \frac{1}{60 + rank_m(d)}$$

---

## 6. Technology Stack Matrix

| Layer | Component | Technology / Library | Purpose |
|:---|:---|:---|:---|
| **Mobile UI** | Frontend Framework | **Flutter 3.x / Dart 3.x** | Cross-platform Material 3 user app, multi-turn chat UI, ActionChips, and language configuration. |
| **Android Native** | Accessibility Service | **Kotlin 1.9+ / Android SDK 26–34** | Real-time window inspection, 600-node DFS walk, settled event debouncing (250ms), and PII redaction. |
| **Android Native** | Visual Overlays | **Jetpack WindowManager / Canvas** | Dual `TYPE_ACCESSIBILITY_OVERLAY` windows: fullscreen passthrough scrim & touchable Step Card. |
| **Android Native** | Inter-Process Bridge | **Pigeon** | Type-safe, compile-time IPC bridge between Flutter Dart and Native Kotlin. |
| **Speech & Audio** | Speech-to-Text | **Wispr Flow Streaming API** | 16 kHz PCM WebSocket streaming transcription supporting English, Tamil, and Hindi. |
| **Speech & Audio** | Text-to-Speech | **Google Cloud Neural TTS / Android TTS** | High-naturalness voice synthesis (`ta-IN-Neural2-A`, `hi-IN-Neural2-A`, `en-IN-Neural2-A`) with disk caching. |
| **Backend API** | Web Framework | **Python 3.12 / FastAPI / Uvicorn** | High-concurrency async REST API and real-time WebSocket event gateway. |
| **Orchestration** | Agent Graph | **LangGraph / LangChain** | State-machine workflow handling intent, grounding, verification, and recovery. |
| **Database** | Relational & Vector | **PostgreSQL 16 + pgvector** | Storage for user sessions, navigation graphs (`nav_apps`, `nav_destinations`, `nav_edges`). |
| **LLM Inference** | Intelligence Providers | **Groq (Llama 3.3 70B & 3.1 8B)** | Sub-second structured JSON reasoning with auto-fallback to standard JSON object parsing. |
| **Vision Fallback** | Visual Fallback | **Google Gemini 2.0 Flash** | Opt-in vision grounding for icon-only buttons on complex, sparse interfaces. |

---

## 7. Repository Structure

```
saarthi/
├── mobile/                                 # Flutter Application & Android Native Core
│   ├── lib/                                # Flutter / Dart UI layer
│   │   ├── core/                           # AppTheme, AppLanguage, BackendAPI client
│   │   ├── features/conversation/          # Chat screen, ActionChips, speech bubbles
│   │   ├── features/home/                  # Voice guidance launcher home screen
│   │   └── features/onboarding/            # Prominent disclosure & permission consent
│   ├── pigeons/saarthi.dart                # Pigeon IPC contract definition
│   └── android/app/src/main/kotlin/ai/saarthi/
│       ├── accessibility/                  # SaarthiAccessibilityService, EventDebouncer
│       ├── screen/                         # ScreenNormalizer, Redactor, ScreenSignature
│       ├── resolve/                        # StepResolver, GuidanceStepNavigator, PlanAhead
│       ├── overlay/                        # OverlayManager, HighlightCanvasView, StepCardView
│       ├── voice/                          # VoiceController, WisprStreamer, TtsSpeaker
│       ├── net/                            # SessionStreamClient, BackendClient, Models
│       └── bridge/                         # SaarthiHostApiImpl (Pigeon bridge)
├── backend/                                # FastAPI & LangGraph Backend
│   ├── app/
│   │   ├── api/v1/                         # REST & WebSocket routes (sessions, voice, health)
│   │   ├── agent/                          # LangGraph state machine
│   │   │   ├── nodes/                      # intent, plan, grounded_plan, verify, recover
│   │   │   ├── graph.py                    # StateGraph assembly
│   │   │   └── state.py                    # Graph state schema definitions
│   │   ├── nav/                            # Navigation graph, hybrid search (pgvector + BM25)
│   │   ├── db/                             # SQLAlchemy models & Alembic migrations
│   │   ├── llm/                            # Groq & Gemini client interfaces
│   │   ├── recipes/                        # JSON task recipes (WhatsApp, Settings, etc.)
│   │   └── safety/                         # ScamGuard, Policy & SensitiveScreenDetector
│   └── tests/                              # Pytest test suite (178 passing tests)
├── scripts/                                # Automation & Developer Utilities
│   ├── dev_phone.ps1                       # Continuous ADB reverse tunnel helper (8010/8000)
│   ├── check_secrets.py                    # Pre-commit secret leak validator
│   └── gen_models.py                       # JSON Schema to Pydantic/Kotlin codegen
├── docker-compose.yml                      # PostgreSQL (pgvector) + FastAPI backend
├── .env.example                            # Template for environment configuration
└── saarthi_kb_seed_v1.json                 # Knowledge base seed (16 apps, 86 destinations)
```

---

## 8. Installation & Setup Guide

### 8.1 Prerequisites

Ensure you have the following installed on your host machine:
- **Python 3.12+**
- **Docker & Docker Compose**
- **Flutter 3.24+ & Dart 3.5+**
- **Android Studio** with Android SDK Platform 34 & Build Tools
- **Physical Android Phone (Recommended)** with Developer Options & USB Debugging enabled

---

### 8.2 Environment Configuration

Copy `.env.example` to `.env` in the repository root and populate the required API keys:

```bash
cp .env.example .env
```

Key variables:

```ini
# Database (PostgreSQL with pgvector)
DATABASE_URL=postgresql+asyncpg://postgres:postgres@localhost:5432/saarthi

# LLM Providers
GROQ_API_KEY=gsk_your_groq_api_key_here
GEMINI_API_KEY=AIzaSy_your_gemini_key_here

# Speech-to-Text (Wispr Flow)
WISPR_ORG_KEY=your_wispr_org_key_here
WISPR_BASE_URL=https://platform-api.wisprflow.ai

# Security & Ports
JWT_SECRET=super_secret_jwt_hmac_signing_key_32_chars_min
BACKEND_PORT=8010
```

---

### 8.3 Backend Deployment (Docker Compose or Native)

#### Option A: Docker Compose (Recommended)
Spins up PostgreSQL 16 (with pgvector) and the FastAPI backend with auto-seeding enabled:

```bash
docker compose up -d --build
```

Verify the health check:
```bash
curl -f http://localhost:8010/v1/health
```

#### Option B: Local Python Development
```bash
cd backend
python -m venv .venv
source .venv/bin/activate  # On Windows: .venv\Scripts\Activate.ps1
pip install -e .
uvicorn app.main:app --host 0.0.0.0 --port 8010 --reload
```

---

### 8.4 Physical Android Phone Setup (USB + ADB Reverse)

When testing on a physical Android phone connected via USB, run the included PowerShell tunnel helper. It ensures the phone can reach the backend at `http://localhost:8010` and `http://localhost:8000`:

```powershell
# In a dedicated terminal, run:
.\scripts\dev_phone.ps1
```

> [!TIP]
> `dev_phone.ps1` runs a continuous watchdog loop that automatically re-establishes `adb reverse tcp:8010 tcp:8010` and `adb reverse tcp:8000 tcp:8010` whenever the phone is reconnected.

---

### 8.5 Building & Launching the Mobile App

1. Connect your physical phone via USB and verify ADB detection:
   ```bash
   adb devices
   ```
2. Navigate to `mobile/`, install Flutter dependencies, and launch:
   ```bash
   cd mobile
   flutter pub get
   flutter run -d <device_id>
   ```
3. **Enable Permissions on Phone:**
   - Launch **Saarthi** on the device.
   - Complete the **Prominent Disclosure** onboarding.
   - In Android System Settings: Enable the **Saarthi Accessibility Service**.
   - Grant the **Microphone** permission.

---

## 9. Testing & Quality Verification

Saarthi features comprehensive automated test suites across all three layers:

### 1. Backend Verification (Pytest, Ruff, Mypy)
```bash
cd backend
# Run all 178 unit, agent, contract, and recovery tests:
pytest -v

# Run code style linter:
ruff check .

# Run strict type checking:
mypy --strict app
```

### 2. Android Native Unit Tests (Kotlin & Robolectric)
```bash
cd mobile/android
# Test StepResolver, GuidanceStepNavigator, and Redactor:
./gradlew :app:testDebugUnitTest

# Verify no teach-mode flags in release configuration:
./gradlew :app:verifyNoTeachModeInRelease
```

### 3. Flutter Tests & Static Analysis
```bash
cd mobile
# Run widget and unit tests:
flutter test

# Run Dart analyzer:
flutter analyze
```

---

## 10. Troubleshooting & FAQ

### Q1: The Flutter app displays "Offline fallback active / Server not connected"
- **Cause:** Port reverse forwarding is not active, or the backend is bound to a different port.
- **Fix:** Ensure the backend is running (`curl http://localhost:8010/v1/health`), and run `.\scripts\dev_phone.ps1` in a separate terminal. `SaarthiBackendApi` automatically probes `localhost:8010`, `localhost:8000`, and `10.0.2.2`.

### Q2: Why does Saarthi spotlight the Back button instead of the next step?
- **Cause:** `GuidanceStepNavigator` detected a `WrongSubScreen` deviation (the user tapped a wrong option or opened a sub-menu).
- **Fix:** This is intended recovery behavior. Saarthi highlights the Back button and displays `[← Go Back]` to guide the user back to the correct path without getting lost.

### Q3: How are passwords and OTPs kept safe?
- **Cause:** Android Accessibility grants raw node access.
- **Fix:** `Redactor.kt` inspects all nodes locally. Any node marked `node.isPassword == true` has its text wiped before any model or network packet sees it. Regex filters scrub Indian OTPs and financial account numbers before creating `RedactedSnapshot`.

### Q4: Does Saarthi support OEM-specific settings menus?
- **Cause:** Samsung, Xiaomi, and Google Pixel devices have different Settings package names.
- **Fix:** Yes. Saarthi maintains package mappings for Samsung (`com.samsung.android.settings`), Xiaomi (`com.miui.securitycenter`), and AOSP (`com.android.settings`).

---

## License

This project is licensed under the Apache 2.0 License. See [LICENSE](LICENSE) for details.

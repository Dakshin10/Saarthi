# Saarthi Architecture Overview

## Overview
Saarthi is a voice-first Android companion in strict **Guide Mode Only**: it reads redacted Accessibility screen state, matches or plans step-by-step instructions, and renders floating visual highlights + spoken captions while the user performs every tap.

## Phase 0 Live-Device Wiring & Architecture Updates
- **Intent & App Inventory (`backend/app/agent/nodes/intent.py`, `plan.py`):**
  - `intent_node` formats up to 150 installed device apps (prioritizing utterance-matched labels) instead of slicing `[:25]`, includes expanded package mappings (Instagram, Spotify, Telegram, Threads, Indian consumer apps), and guards against false `unsupported_sensitive` / `out_of_scope` misclassifications when no payment/OTP intent is present.
  - Non-control task turns reset stale prior-turn `plan`, `high_level_plan`, `live_agent_active`, and `steps_done` so multi-turn sessions across different apps stay isolated.
- **Knowledge Base & Grounded/Structured Planning (`backend/app/main.py`, `llm/groq.py`, `nodes/grounded_plan.py`, `nodes/plan.py`):**
  - Startup auto-seeds built-in recipes (`import_all_recipes`) and `saarthi_kb_seed_v1.json` (`import_kb_seed`) into PostgreSQL whenever `nav_destinations` is empty (`nav_apps=16`, `nav_destinations=86`, `nav_edges=255`).
  - `GroqLLMClient.structured` injects compact JSON schema instructions when falling back from strict `json_schema` (HTTP 400) to `json_object`.
  - `grounded_plan.py` uses a dedicated step-list system prompt (`_GROUNDED_PLAN_SYSTEM_PREFIX`) and strips JSON artifacts; `plan_node` deterministically falls back to matched local recipes if structured planning fails.
- **Mobile Directive Parsing & Live In-App Progression (`mobile/lib/core/backend_api.dart`, `SessionStreamClient.kt`, `SaarthiAccessibilityService.kt`, `SensitiveScreenDetector.kt`, `sessions.py`):**
  - Flutter resolves package display names from `_installedApps` first (never showing raw `.android` suffixes) and hides synthetic `"1. Open ..."` cards on `ASK`/`HOLD` directives.
  - `SessionStreamClient` initializes `seqCounter` from the session `eventSeq` and synchronizes with server `Ack` frames; `SaarthiAccessibilityService` bypasses static `PlanAheadExecutor` when `liveAgentMode=true` and continues scanning screens until the backend emits `CompleteDirective`.
  - `SensitiveScreenDetector` suppresses passive chat-list `"Pin chat"` / Tamil `"பின்"` ("Back") / message snippet false positives while keeping password, payment-package, and PIN/CVV/OTP entry holds intact; backend clears sticky `is_sensitive` flags on new utterances and non-sensitive screens.

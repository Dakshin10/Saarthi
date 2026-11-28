# Saarthi AI — Engineering Docs

**Your voice, your guide, your independence.**
A voice-first Android companion that listens in Tamil, English or a mix of the two, reads the screen the user is looking at, highlights the exact control to tap, and walks them through the task one step at a time.

This folder is the engineering source of truth. It refines the original blueprint, fixes several technical problems in it, and lists the edge cases the build has to handle.

| File | What's inside |
|---|---|
| [01-architecture.md](01-architecture.md) | Design principles, system diagram, components, guidance loop, fast-path/slow-path design, state machine, latency budget, final stack, repo layout |
| [02-voice-pipeline-wispr-flow.md](02-voice-pipeline-wispr-flow.md) | Wispr Flow integration end to end: auth, audio capture, VAD, WebSocket protocol, context biasing, transcript handling, fallbacks, TTS |
| [03-screen-understanding-and-guidance.md](03-screen-understanding-and-guidance.md) | Accessibility service, screen normalization, OCR fallback, overlay windows, highlight placement, off-screen targets |
| [04-agent-and-reasoning.md](04-agent-and-reasoning.md) | LangGraph graph, state, Gemini schemas and prompts, verification, recovery, task recipes (RAG) |
| [05-edge-cases.md](05-edge-cases.md) | Edge-case catalogue (~100 cases) with detection and handling |
| [06-api-and-data.md](06-api-and-data.md) | REST contracts, JSON schemas, error model, database tables, retention |
| [07-privacy-safety-compliance.md](07-privacy-safety-compliance.md) | Play accessibility policy, consent, redaction, sensitive-app handling, action risk tiers |
| [08-build-plan-and-demo.md](08-build-plan-and-demo.md) | Day-0 risk spikes, 7-day two-person plan, test matrix, metrics, demo script and backup plan |

---

## The 15 decisions that changed from the original blueprint

1. **Wispr Flow is the primary speech engine, through its official Voice Interface API.** The device streams audio straight to Wispr's client WebSocket using a short-lived JWT minted by our backend. The org API key never ships in the APK.
2. **Audio never passes through our backend.** Only text and a redacted screen summary do. This cuts latency and shrinks our privacy footprint.
3. **Tap-to-talk with automatic end-of-speech detection, not hold-to-talk.** Holding a button is hard for many elderly users. A local VAD decides when they've finished.
4. **Wispr does not cover everything, so the pipeline fills the gaps.** We add local VAD, Android TTS (Wispr has no speech output), and a three-level STT fallback chain (Wispr WebSocket → Wispr REST → Android on-device recognizer).
5. **All in-app guidance UI (mic bubble, step card, highlight) is a native Kotlin overlay owned by the AccessibilityService.** When the user is inside WhatsApp, the Flutter activity is in the background and cannot draw. The mock-up's step cards over WhatsApp need this.
6. **The highlight layer passes touches through** (`FLAG_NOT_TOUCHABLE`), so the user's tap lands on the real button underneath. Without this the product doesn't work at all.
7. **Fast path / slow path.** The plan carries a `target_spec` for each step. An on-device matcher resolves most steps in milliseconds with no LLM call. Gemini is called only when the matcher is unsure.
8. **One event-driven loop endpoint** (`POST /sessions/{id}/events`) replaces the blueprint's 10 chatty endpoints.
9. **Snapshot-scoped element IDs.** Every directive names the screen snapshot it was computed for, and the device rejects stale ones.
10. **Separate `speech_text` and `caption_text`.** TTS reads Tamil script, while the caption shows the exact on-screen label (often English), so what the user hears and what they look for both make sense.
11. **ML Kit OCR does not read Tamil script.** For phones with a Tamil-language UI, the fallback is Gemini vision on a redacted screenshot (opt-in), not ML Kit.
12. **Intent echo before acting.** Wispr returns no confidence score, so Saarthi confirms the goal in one short sentence before starting a multi-step plan.
13. **Local control grammar.** "Repeat", "slower", "stop", "back", "done" in Tamil and English are handled on-device with no round trip.
14. **"Shall I open WhatsApp for you?"** Launching an app via intent is a low-risk, high-value action. It saves elderly users from hunting through launchers and folders. Highlight-the-icon remains available.
15. **Sensitive-screen hold.** Password fields, OTP screens, `FLAG_SECURE` windows and payment apps switch Saarthi to explain-only mode and stop all screen data leaving the device.

## Non-negotiables

- MVP is **guided mode**: Saarthi points, the user taps. Assisted actions stay narrow, deterministic and user-confirmed.
- Never fabricate a target. If Saarthi can't find it, it says so and asks.
- The accessibility purpose is real and documented (see 07). Don't ship an autonomous cross-app agent and assume Play will accept it.
- Measure, don't assume: Tamil/code-mixed accuracy on Wispr gets tested on Day 0 with real elderly voices before the rest of the voice pipeline is built.

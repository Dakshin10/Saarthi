# 08 — Build Plan, Testing and Demo

## 1. Day 0: risk spikes (do these before anything else)

Each spike has a pass/fail gate. If one fails, switch to its plan B immediately rather than discovering it on Day 6.

| # | Spike | Owner | Gate | Plan B |
|---|---|---|---|---|
| S1 | **Wispr on Tamil/Tanglish**: record 30 utterances from 3+ speakers (at least 2 elderly), send via REST, read transcripts | Dev 2 | Gemini extracts the right intent from ≥ 90% (quiet) | Keep Wispr for English/Tanglish; route Tamil-dominant users to Android recognizer; say so in the pitch |
| S2 | **Wispr WebSocket round trip** from a Kotlin test app: token mint → auth → 1 s packets → commit → final | Dev 1 | Final transcript < 1.5 s after commit on 4G | REST with buffered audio |
| S3 | **Background mic**: FGS (microphone) started from overlay bubble tap while WhatsApp is in front, on Android 13/14/15 phones | Dev 1 | Non-silent audio on all test phones | "Bring Saarthi forward" capture mode |
| S4 | **WhatsApp tree**: dump the accessibility tree on home → menu → Settings → Chats → Font size dialog | Dev 1 | Every target in the flow has text/desc or a stable view ID | Region/role matching + visual fallback |
| S5 | **Overlay alignment + touch pass-through** on a notched phone with gesture nav | Dev 1 | Ring aligned within 4 dp; tap reaches WhatsApp | Fix insets/cutout mode before moving on |
| S6 | **Tamil TTS** on test phones: voice installed? Pronunciation of English UI words inside Tamil text | Dev 2 | Native speaker rates it understandable | Transliteration rules or cloud TTS |

---

## 2. Seven-day plan (two developers, parallel tracks)

Contract first: on Day 1 morning, both devs agree on the JSON schemas in 06 and the bridge (Pigeon) interface. After that, each track works against mocks.

| Day | Dev 1 — Android / Flutter | Dev 2 — Voice + AI backend |
|---|---|---|
| 0 | Spikes S2–S5 | Spikes S1, S6; FastAPI skeleton; Wispr token endpoint |
| 1 | Flutter home, onboarding (a11y disclosure → enable service → battery exemption → TTS voice check), Pigeon bridge | Schemas + Pydantic models; `/devices/register`, `/voice/token`, `/sessions`; mock `/events` returning canned directives |
| 2 | VoiceController: AudioRecord, VAD, packetizer, WisprStreamer, earcons, half-duplex, control grammar | LangGraph skeleton: route → intent → plan → confirm → respond; Gemini structured output; WhatsApp font-size recipe |
| 3 | AccessibilityService, ScreenNormalizer, Redactor (+ unit tests), screen signature | resolve / verify / recover nodes; snapshot validation; safety node + deny-list |
| 4 | OverlayManager: highlight (pass-through), step card placement, mic bubble; TTS speaker | Speech/caption generation in Tamil style; filler and error messages; rate limiting; usage logging |
| 5 | StepResolver fast path + local verification; wire to real backend end to end | Agent eval harness on captured screen fixtures; prompt tuning; second recipe (Android display/font size) |
| 6 | Edge cases P1 from 05 (wrong tap, menu closed, left app, idle, stop, call interrupt, stale snapshot) | Recovery strategies; graceful exit; sensitive hold; latency profiling |
| 7 | Device matrix testing, polish, demo build | Demo script rehearsal with real elderly user if possible; backup video; pitch deck numbers |

Rule for both tracks: **a feature isn't done until it works on a physical phone with WhatsApp installed.** Emulators hide overlay, mic and OEM issues.

---

## 3. Test strategy

### 3.1 Automated

| Layer | Tests |
|---|---|
| Redactor | Fixture strings for every pattern in 07 §3, including false-positive checks (times, dates, prices that aren't OTPs) |
| StepResolver | Captured snapshots (JSON) per screen → expected target; ambiguous cases must return "ambiguous" |
| Agent | `eval/` harness: 50 recorded snapshot sequences × expected directives; track target accuracy and invalid-JSON rate per prompt version |
| Contracts | Schema validation tests on both sides from shared JSON Schema |
| Control grammar | Tamil/English/Tanglish phrase list → expected command; long utterances must not match |

### 3.2 Device matrix (minimum)

| Device class | Why |
|---|---|
| Pixel (stock Android 14/15) | Reference behaviour |
| Samsung mid-range (One UI) | Biggest market share; different Settings layout |
| Xiaomi/Redmi (HyperOS/MIUI) | Aggressive background killing, autostart permission |
| Low-end Android Go or 3 GB RAM phone | Performance, memory |
| Phone with notch + gesture nav | Overlay alignment |
| Phone set to Tamil UI language | Label matching, captions |

### 3.3 Usability sessions

Five or more elderly participants, ideally including people who currently ask family for phone help. Tasks: WhatsApp font size, turn on Wi-Fi, make phone text bigger. Measure with and without Saarthi. Observe silently; note where they hesitate, what words they use, and whether they trust the highlight.

---

## 4. Success metrics

| Metric | Target (MVP) |
|---|---|
| Task completion rate (supported tasks) | ≥ 85% |
| Intent accuracy from voice | ≥ 90% quiet, ≥ 80% noisy |
| Correct target highlighted on first try | ≥ 90% |
| Recovery success after a wrong tap | ≥ 80% |
| Fast-path share of steps (no Gemini call) | ≥ 60% |
| Median screen-change → next instruction | < 0.8 s fast path, < 2.5 s slow path |
| Gemini calls per completed task | ≤ 3 |
| Users completing without outside help | Track; compare with baseline |

---

## 5. Hackathon demo (≈ 4.5 min)

| Time | Beat | What judges see |
|---|---|---|
| 0:00–0:30 | Problem | Short story: a grandmother who calls her son every time she wants WhatsApp text bigger |
| 0:30–0:50 | Open Saarthi | Big mic, Tamil UI |
| 0:50–1:10 | Voice request | Tap once, say "WhatsApp-la font size perusa maathanum" — no button holding |
| 1:10–1:25 | Intent echo | Saarthi: "WhatsApp-la ezhuthu perusa pannanum, sariya?" — "Aama" |
| 1:25–1:45 | Step 1 | Offers "WhatsApp open pannatta?" or highlights the icon on the launcher |
| 1:45–2:30 | Steps 2–3 | Ring on ⋮, then Settings; spoken Tamil + English caption |
| 2:30–2:50 | **Planned wrong tap** | Presenter taps "Starred messages" on purpose → Saarthi notices and guides back. This is the moment that shows it isn't a scripted video |
| 2:50–3:20 | Steps 4–5 | Chats → Font size → Large; Saarthi verifies and confirms |
| 3:20–3:35 | Safety beat | Open an OTP SMS: Saarthi refuses to read it and warns never to share OTPs |
| 3:35–4:30 | Architecture + impact | One diagram: Wispr Flow voice → on-device perception → Gemini reasoning → verified guidance. Numbers from your eval (completion rate, latency) |

### Demo risk controls

- **Network**: bring your own hotspot; test the venue Wi-Fi only as backup.
- **Recipe cache**: the WhatsApp font-size plan is cached on device after the first run, so the flow still works if Gemini is slow. Every step is still verified live on the real screen, so be ready to explain that honestly if asked.
- **Reset script**: an adb command to set WhatsApp font back to Medium and return to the launcher between rehearsals.
- **Backup video** of a clean run, recorded on Day 7.
- **Two phones** prepared identically.
- **Noise**: use a clip-on mic or hold the phone close in a loud hall; test the hall the morning of the event.
- Disable notifications (Do Not Disturb) except the planned OTP SMS.

### Lines for the judges

- "Wispr Flow turns natural Tamil-English speech into text; Saarthi turns that into one safe, verified step at a time on the user's real screen."
- "Every instruction is checked against what actually happened. Tap the wrong thing and Saarthi notices."
- "It never touches OTPs, passwords or payment screens. Scam safety is built in, not bolted on."

---

## 6. After the hackathon

1. User research with elderly participants to establish the accessibility need formally (required for a credible Play declaration).
2. More recipes: Wi-Fi, Bluetooth, phone text/display size, sending a photo on WhatsApp, video call.
3. Scam-safety explainer as a first-class feature ("Is this message safe?").
4. More languages: Hindi, Telugu, Malayalam, Kannada (re-run the Wispr eval per language).
5. Family helper: a trusted contact the user can invite into a session, with explicit consent each time.
6. Play policy review and the accessibility declaration.

# 02 — Voice Pipeline (Wispr Flow)

Saarthi is voice-first, so this pipeline is the product. This document covers capture → transcription → understanding hand-off → spoken reply, built on the **Wispr Flow Voice Interface API**.

> Source of truth for the API: https://api-docs.wisprflow.ai (index at `/llms.txt`). Re-check the WebSocket Quickstart before coding, because the docs are still evolving (see §12).

---

## 1. What Wispr Flow gives us, and what it doesn't

| Wispr Flow provides | We must add ourselves |
|---|---|
| Speech-to-text over WebSocket (recommended) or REST | **Voice activity detection** / end-of-speech |
| Client-side auth with short-lived JWTs, so the device talks to Wispr directly | **Text-to-speech** (Wispr is input-only) |
| `language` hint list (ISO 639-1) | Proof that Tamil + Tamil-English code-mix is accurate enough (Day-0 test) |
| `context` object to bias recognition (app info, dictionary words, conversation history, screen text) | A **confidence signal** (none documented), handled by intent echo |
| Detected language in the response | Fallback STT when Wispr is unreachable |
| Warm-up endpoint to cut first-request latency | Usage limits (the dashboard has none, so we enforce them in the backend) |

Documented constraints that shape the design:

- Audio: base64 (or binary via MessagePack) **single-channel 16-bit PCM at 16 kHz**.
- Send audio in **equal-duration chunks, ideally 1 s**. Unequal durations can cause failures.
- End the stream with a `commit` carrying `total_packets`.
- Interim results arrive only about every 30 s, so for short utterances, expect **only the final result**. Don't design UI around live word-by-word captions.
- Max 25 MB or 6 minutes per request (irrelevant for our 2–20 s utterances).

---

## 2. Authentication flow

```mermaid
sequenceDiagram
  participant D as Device
  participant B as Saarthi backend
  participant W as Wispr Flow

  D->>B: POST /v1/voice/token (device JWT)
  B->>B: Rate-limit check (per install, per day)
  B->>W: POST /generate_access_token (org key fl-xxxx, client_id=install_uuid, duration=900s)
  W-->>B: client JWT
  B-->>D: {token, expires_at}
  D->>W: wss://platform-api.wisprflow.ai/api/v1/dash/client_ws?client_key=Bearer%20<JWT>
```

Rules:

- **Org key only on the backend**, in Secret Manager. Never in the APK, never in Flutter assets.
- `client_id` = a random per-install UUID (pseudonymous, not phone number or name). Keep it stable per install, as the docs require it to be consistent per user.
- Token lifetime 10–15 minutes. Refresh at 80% of lifetime in the background. Refresh immediately on a `401 Token has expired`.
- Revoke all tokens for a `client_id` on abuse detection, account deletion or uninstall-detected (missed heartbeats).
- Store the token in memory (or EncryptedSharedPreferences if it must survive process death).

---

## 3. Audio capture

```kotlin
val SAMPLE_RATE = 16_000
val recorder = AudioRecord.Builder()
    .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
    .setAudioFormat(
        AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
    )
    .setBufferSizeInBytes(AudioRecord.getMinBufferSize(
        SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) * 4)
    .build()

// Attach platform effects where available
if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(recorder.audioSessionId)
if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(recorder.audioSessionId)
```

- **Source**: `VOICE_RECOGNITION` gives the least-processed signal on most devices. Compare against `VOICE_COMMUNICATION` (better echo cancellation) on Day 0 with a TV playing in the background.
- **Frames**: read 20 ms frames (320 samples) for VAD; accumulate 50 frames into one **1.0 s packet** for Wispr.
- **Volume per packet**: the API asks for a volume value per packet. Send normalized RMS (0–1) of the packet.
- **Last packet**: pad with silence (zeros) to exactly 1.0 s so every packet has the same duration.

### Microphone while another app is in front

During guidance the user is inside WhatsApp, and Saarthi's activity is in the background. Android restricts background microphone access.

- Run capture inside a **foreground service with `foregroundServiceType="microphone"`** (Android 14+ also needs `FOREGROUND_SERVICE_MICROPHONE`), showing a persistent "Saarthi is helping you" notification.
- Start capture only from a **user tap on Saarthi's own overlay bubble**.
- **Day-0 spike**: confirm on Android 13, 14 and 15 test phones that a capture started this way records real audio (not silence) while WhatsApp is in front. If it doesn't on some OEM, the fallback is "bring Saarthi forward" on mic tap: briefly show a translucent Saarthi activity, capture, then return. This is uglier but always works.

---

## 4. Turn-taking and endpointing

Elderly users pause mid-sentence, speak slowly, and may not know when to stop. The design:

| Parameter | Default | Notes |
|---|---|---|
| Mode | **Tap to start**, auto-stop on silence, tap again to stop early | No hold-to-talk |
| No-speech timeout | 6 s → spoken reprompt once → 6 s → stop listening | "Naan kekkuren, sollunga" / "I'm listening, go ahead" |
| End-of-speech silence | 1.4 s (adaptive 1.0–2.0 s) | Lengthen if a user's last 3 utterances were cut off |
| Max utterance | 20 s | Then commit automatically |
| Min speech to send | 300 ms of voiced audio | Shorter → treat as accidental tap |
| Earcons | Rising tone = listening, falling tone = got it | Plus haptic tick |
| Visuals | Pulsing bubble + live level meter | Level meter is local, not a transcript |

**Half-duplex by default**: the mic never opens while TTS is speaking. Tapping the bubble during speech **stops TTS and opens the mic** (barge-in by tap, not by voice, which avoids echo and the TV problem).

**Streaming strategy for low latency**

1. When a guidance session starts: call warm-up, fetch/refresh token.
2. When the mic bubble becomes visible: pre-open the WebSocket and authenticate. Re-open lazily if it idles out.
3. On tap: begin streaming packets **as they're captured**, so Wispr has most of the audio before end-of-speech.
4. On VAD end: send the padded last packet, then `commit`.
5. Await the final result with a timeout of 4 s, then go to the fallback (§8).

---

## 5. WebSocket client (Kotlin sketch)

```kotlin
class WisprStreamer(
    private val http: OkHttpClient,
    private val tokens: TokenStore,
) {
    private var ws: WebSocket? = null
    private var position = 0            // packets sent so far
    private val result = CompletableDeferred<WisprResult>()

    suspend fun open(ctx: WisprContext) {
        val jwt = tokens.validWisprToken()
        val url = "wss://platform-api.wisprflow.ai/api/v1/dash/client_ws" +
                  "?client_key=Bearer%20$jwt"
        ws = http.newWebSocket(Request.Builder().url(url).build(), listener)
        ws!!.send(Json.encodeToString(startMessage(ctx)))   // see §12 on "start" vs "auth"
        awaitAuthAck(timeoutMs = 2_000)
    }

    fun append(packets: List<ShortArray>, volumes: List<Float>) {
        val msg = AppendMessage(
            position = position,
            audioPackets = AudioPackets(
                packets = packets.map { it.toBase64Pcm() },
                volumes = volumes,
                packetDuration = 1.0,
                audioEncoding = "wav",
                byteEncoding = "base64",
            )
        )
        ws?.send(Json.encodeToString(msg))
        position += packets.size
    }

    fun commit() = ws?.send("""{"type":"commit","total_packets":$position}""")

    private val listener = object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            val r = Json.parseToJsonElement(text).jsonObject
            when (r["status"]?.jsonPrimitive?.content) {
                "auth" -> authAck.complete(Unit)
                "text" -> if (r["final"]?.jsonPrimitive?.boolean == true)
                              result.complete(parseText(r))
                          else lastInterim = parseText(r)
                "error" -> result.completeExceptionally(WisprError(text))
            }
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, resp: Response?) {
            result.completeExceptionally(t)
        }
    }
}
```

Things to verify in the Day-0 spike (the docs are ambiguous):

- Whether each packet is raw PCM samples or must carry a WAV header (`audio_encoding: "wav"` with "pcm wav data").
- The exact first-message `type` (§12).
- Whether the "final" response reliably has `final: true` (the docs' sample final response shows `false`). Also treat socket close after a `text` message as final.

Enable MessagePack binary mode later if bandwidth on 3G/4G matters. It roughly removes the base64 overhead.

---

## 6. Context biasing (what we send in `context`)

Wispr can use context to get names and terms right. We use it, but sparingly, because everything sent here leaves the device.

```json
{
  "language": ["ta", "en"],
  "context": {
    "app": { "name": "Saarthi", "type": "ai" },
    "dictionary_context": [
      "WhatsApp", "Settings", "Font size", "Chats", "Wi-Fi", "Bluetooth",
      "Saarthi", "Chrome", "YouTube", "Gallery"
    ],
    "user_identifier": "inst_7f3c…",
    "conversation": {
      "id": "sess_01J…",
      "messages": [
        { "role": "assistant", "content": "WhatsApp text-a perusa pannanum, sariya?" }
      ]
    }
  }
}
```

| Field | Policy |
|---|---|
| `language` | `["ta","en"]` from the user's language preference. Two codes = restricted auto-detect. Never a single code for code-mixed users, since that forces one language. |
| `app.type` | `ai`, as the user is talking to an assistant. |
| `dictionary_context` | Static Saarthi vocabulary + names of supported apps + up to 15 short labels from the **current redacted** screen. **No contact names** unless the user opts in. |
| `conversation` | Last 1–3 Saarthi turns. Helps resolve "aama", "adhu", "that one". |
| `screenshot`, `content_text`, `content_html` | **Never sent.** Screen context goes to our backend only, after redaction. |
| `user_first_name` / `last_name` | Omit. |

---

## 7. Transcript handling

```mermaid
flowchart TD
  T[Final transcript] --> E{Empty / filler only / < 2 chars?}
  E -- yes --> R1[Reprompt: 'Puriyala, thirumba sollunga']
  E -- no --> C{Local control grammar match?}
  C -- yes --> L[Handle on device: repeat, slower, louder, stop, back, yes, no, done]
  C -- no --> S[Script detection: Tamil / Latin / mixed]
  S --> B[Send to backend with raw text + detected_language]
  B --> I{Intent clear?}
  I -- multi-step task --> CE[Intent echo + confirm]
  I -- ambiguous --> Q[One clarifying question]
  I -- question / explain --> A[Answer]
```

**Local control grammar (starter list; validate with native speakers)**

| Command | English | Tamil / Tanglish variants |
|---|---|---|
| REPEAT | repeat, say again, what | thirumba sollunga, innoru thadava, enna sonneenga, திரும்ப சொல்லுங்க |
| SLOWER | slower, slowly | mella pesunga, medhuva, மெதுவா |
| LOUDER | louder | sathama, konjam sathama |
| STOP | stop, cancel | nippattunga, niruthunga, venaam, போதும் |
| BACK | go back, previous | pinnadi, munnadi step |
| YES | yes, ok, correct | aama, sari, ok, seri, ஆமா |
| NO | no, wrong | illa, venaam, thappu |
| DONE | done, did it | panniten, aachu, mudinjiruchu |
| HELP | I'm lost, help | puriyala, enna pannanum |

Match on normalized text (lowercase, Tamil-script and romanized forms, fuzzy ratio ≥ 0.85, whole utterance ≤ 4 words). Longer utterances always go to the backend, so "no, I meant Instagram" isn't swallowed as NO.

**Intent echo policy** (the substitute for a confidence score): before starting any task with ≥ 2 steps, say back the goal in ≤ 10 words and wait for YES/NO. Skip the echo for single-step and explain-only requests, and when the user explicitly says "seekiram" / "quickly" in their preferences.

---

## 8. Fallback chain

| Level | Trigger | Engine | User-visible effect |
|---|---|---|---|
| L1 | Default | Wispr WebSocket | — |
| L2 | WS fails to open/auth within 2 s, or socket error mid-stream (audio is buffered locally) | Wispr REST (`/client_api`) with the buffered WAV | Slightly slower |
| L3 | Wispr unreachable or 2 consecutive errors (circuit breaker opens for 5 min) | Android `SpeechRecognizer` (on-device `ta-IN`/`en-IN` where installed) | Possibly lower accuracy on code-mix |
| L4 | No network and no on-device model | Typed input + big quick-action buttons in the step card | "Network illa. Button-a use pannunga." |

The utterance audio is kept in memory (never on disk) until a transcript is accepted, so L2 can reuse it without asking the user to repeat.

---

## 9. Text-to-speech

- **Engine**: Android `TextToSpeech`. At onboarding, check `isLanguageAvailable(Locale("ta","IN"))` and whether voice data is installed. If not, walk the user (or their family member) through installing it, and fall back to English voice meanwhile.
- **Rate**: default 0.85 for elderly users; persisted preference; "mella pesunga" lowers by 0.1 down to 0.6.
- **Two strings per instruction** from the agent:
  - `speech_text`: Tamil script, UI words transliterated or kept in English as the Day-0 listening test decides. Example: "மேலே வலது பக்கம் இருக்குற மூணு புள்ளியை தொடுங்க".
  - `caption_text`: what the user looks for on screen, with exact on-screen label. Example: "Tap ⋮ (More options) — top right".
- **Audio focus**: request `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` so music/videos duck rather than stop.
- **Replay cache**: keep the last instruction's text so REPEAT is instant.
- **Chunking**: split at sentence boundaries; never > 2 sentences per turn.
- **Hearing support**: captions are always on; volume boost preference; optional vibration pattern on each new instruction.

---

## 10. Usage, cost and abuse control

The Wispr dashboard has no usage caps, so the backend enforces them:

- Per install: max N minutes of audio/day (start with 20), max 20 s per utterance (enforced on device too), max 60 token mints/day.
- Device reports seconds streamed per utterance; backend aggregates into `usage_voice`.
- Anomaly rule: > 3× daily median → revoke client tokens, require re-registration.

---

## 11. Evaluation (Day 0, before building the rest)

| Item | Detail |
|---|---|
| Speakers | ≥ 5, including ≥ 3 aged 60+, mixed gender, at least one with a strong regional accent |
| Utterances | 60 task requests + 30 control commands + 10 off-topic, in Tamil, English and Tanglish |
| Conditions | Quiet room, TV at normal volume, ceiling fan, outdoor street |
| Metrics | Intent accuracy (after Gemini), WER/CER on Tamil script, control-command accuracy, commit→final latency p50/p95 |
| Compare | Wispr vs Android on-device recognizer on the same audio |
| Also check | Output script for Tamil speech (Tamil script vs romanized vs translated to English), and how `detected_language` behaves on code-mix |
| Gate | Intent accuracy ≥ 90% in quiet, ≥ 80% with TV. If Wispr misses badly on Tamil, keep Wispr for English/Tanglish and route `ta`-dominant users to the fallback, but report it honestly in the pitch |

Wispr Flow is tuned for dictation, so it may tidy, punctuate or reformat speech. That's fine for intent extraction, but check that it doesn't "correct" Tamil words into unrelated English ones.

---

## 12. Known documentation ambiguities (verify in the spike)

| Topic | Ambiguity | Plan |
|---|---|---|
| First message type | Overview says the first message is a **start** message; the step-by-step guide shows `type: "auth"` with `access_token` | Follow the WebSocket Quickstart; log the server's first response |
| `access_token` in body vs `client_key` in URL | Client-auth URL already carries the JWT | Try URL-only first; add body token if rejected |
| Final flag | Sample "final transcription" shows `final: false` | Treat `final: true` **or** socket close after a `text` message as final |
| Packet format | "wav" + "pcm wav data" | Test raw PCM first, then WAV-headered packets |
| Interim cadence | "roughly every 30 seconds" | Don't build live captions on Wispr interim results |
| Tamil support | "100+ languages" without a published list | Measure (§11) |

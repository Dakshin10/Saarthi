# P1 Edge-Case Hardening Checklist (`eval/p1_checklist.md`)

| ID | Case | Implementing File / Test | Status |
|---|---|---|---|
| A1 | Accidental tap, no speech | `VoiceController` / VAD < 300 ms guard | Pending device VAD fixture |
| A2 | Starts talking late | 6 s reprompt + 6 s stop | Pending device VAD fixture |
| A3 | Pauses mid-sentence | Adaptive 1.0–2.0 s end-silence | Pending device VAD fixture |
| A8 | Empty / filler transcript | `intent_node` / `VoiceController` filter | Verified in `intent_node` |
| A9 | "whats up" for WhatsApp | App-name fuzzy normalization | Pending P5 unit test |
| A10 | Tamil returned in 3 scripts | `ControlGrammar.kt` + `intent_node` | Verified in `test_intent.py` |
| A11 | Code-mix detected as one language | `intent_node` ignores `detected_language` | Verified in `test_intent.py` |
| A12 | Wispr socket fails to open | `FallbackRecognizer.kt` L1 → L2 REST | Implemented; pending mock WS |
| A14 | Wispr token expired | `TokenStore.kt` 80% / 401 refresh | Implemented |
| A15 | Mic permission revoked | `OnboardingScreen` + typed fallback | Implemented |
| A18 | Silent background mic | Forward capture mode | Pending device check |
| A19 | Speaks during TTS | Half-duplex barge-in | Pending device check |
| B2 | Tamil TTS missing | `OnboardingScreen` step 6 | Implemented; pending device |
| C1 | A11y service disabled/killed | `HomeScreen(accessibilityEnabled: false)` | Verified in `preferences_history_test.dart` |
| C4 | Duplicate labels | `StepResolver.kt` returns `AMBIGUOUS` | Implemented |
| C5 | Event storm | `EventDebouncer.kt` + `ScreenSignature.kt` | Implemented |
| C7 | Target below fold | `ScrollHintDirective` | Schema & fixture verified |
| C9 | Popup in separate window | `SaarthiAccessibilityService` + normalizer | Pending device check |
| C10 | Dark mode | `#FFB300` amber + 2 dp dark outline | Pending device check |
| C14 | Stale element ID | `SessionCoordinator.acceptDirective` + `resolve.py` | Verified in `test_agent_p8.py` |
| C15 | Very large snapshot | `ScreenNormalizer.MAX_ELEMENTS = 60` + `truncated` | Implemented |
| D1 | Highlight blocks tap | `FLAG_NOT_TOUCHABLE` overlay | Pending device check |
| D2 | Card covers target | `CardPlacement.kt` (`target + 24 dp`) | Implemented |
| D4 | Notch misalignment | Cutout mode ALWAYS | Pending device check |
| D5 | Target moves | `node.refresh()` re-anchor | Pending device check |
| E1 | Wrong tap | `recover.py` `"Starred messages"` | Verified in `test_agent_p8.py` |
| E2 | Tap outside, menu closes | `recover.py` menu closed | Verified in `test_agent_p8.py` |
| E3 | Idle user | `USER_IDLE` event → `AskDirective` | Verified in `sessions.py` |
| E4 | Says "done" but didn't | `verify_node` postcondition check | Verified in `test_agent_p8.py` |
| E5 | Acts before Saarthi speaks | Postcondition skip-ahead | Pending device check |
| E11 | Backs out of the app | `recover.py` `left_app` → `OPEN_APP` | Verified in `test_agent_p8.py` |
| E12 | Says "stop" | `ControlGrammar.Command.STOP` | Implemented |
| E15 | "Do it for me" | `SessionCoordinator.ALLOWED_ASSIST_ACTIONS` | Implemented |
| F1 | Incoming call | `SessionCoordinator.State.PAUSED` | Implemented |
| F2 | Screen off | `SessionCoordinator.State.PAUSED` | Implemented |
| F9 | App layout changed | `recover.py` 1 re-plan + `recipe_stale` | Verified in `test_agent_p8.py` |
| G1 | Restricted settings | `OnboardingScreen` step 2 | Implemented; pending device |
| G2 | OEM battery killer | `OnboardingScreen` step 5 | Implemented; pending device |
| H2 | Slow network | `MESSAGE_CATALOGUE["filler_slow_path"]` | Verified in `test_style_p10.py` |
| H3 | Gemini timeout/5xx | `call_gemini_structured` + `plan_node` | Verified in `test_intent.py` |
| H4 | Invalid JSON / unknown target | `call_gemini_structured` retry + `resolve.py` | Verified in `test_intent.py` & `test_agent_p8.py` |
| H6 | Wispr outage | `FallbackRecognizer.kt` 5-min circuit breaker | Implemented |
| H9 | Out-of-order directives | `sessions.py` (`409 STALE_EVENT`) + `SessionCoordinator` | Verified in `test_api_p3.py` |
| I1 | Password field | `ScreenNormalizer` `isPassword` guard | Implemented |
| I2 | OTP visible | `Redactor.isSensitiveOtpContext` + `safety_node` | Verified in `test_agent_p8.py` |
| I3 | Banking/UPI app | `DENY_PACKAGES` + `safety_node` `HOLD` | Verified in `test_agent_p8.py` |
| I4 | `FLAG_SECURE` window | `SensitiveHold` | Pending device check |
| I5 | Payment confirmation | `safety_node` `_is_payment_or_otp_screen` | Verified in `test_agent_p8.py` |
| I6 | Send money / share OTP request | `is_refused_intent` + `safety_node` | Verified in `test_agent_p8.py` |
| I9 | Contact names / messages | `Redactor.kt` | Implemented |
| J1 | Non-existent feature in plan | `recover.py` re-plan + honest `END` | Verified in `test_agent_p8.py` |
| J2 | Plausible wrong element | `verify_node` fail → `recover_node` | Verified in `test_agent_p8.py` |
| J3 | Infinite loop | `MAX_FAILURES_PER_STEP=3`, `MAX_DIRECTIVES_PER_TASK=25` | Verified in `test_agent_p8.py` |
| J5 | Caption label not on screen | `validate_and_rewrite_resolution` | Verified in `test_agent_p8.py` |
| J7 | Ambiguous goal | `intent_node` `ASK` with chips | Verified in `test_intent.py` |

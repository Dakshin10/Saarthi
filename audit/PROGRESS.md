# Build progress

## R1 — DONE-UNVERIFIED

- Files changed: `mobile/android/app/src/main/res/xml/saarthi_accessibility.xml`, `mobile/android/app/src/main/kotlin/ai/saarthi/accessibility/SaarthiAccessibilityService.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/screen/ScreenNormalizer.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/resolve/StepResolver.kt`, `mobile/android/app/src/test/kotlin/ai/saarthi/screen/ScreenPerceptionTest.kt`, `mobile/android/app/src/test/kotlin/ai/saarthi/resolve/GuidanceAndOverlayTest.kt`.
- Tests added: clickable labelled node at index 75 survives the 60-node cap; `ok` does not match `booking`; `on` does not match `notifications`.
- Commands run: `cd mobile/android && .\\gradlew.bat testDebugUnitTest --tests ai.saarthi.screen.ScreenPerceptionTest --tests ai.saarthi.resolve.GuidanceAndOverlayTest` — blocked before compilation because `mobile/android/local.properties` is absent (`flutter.sdk` is required by `settings.gradle.kts`). A prior sandboxed invocation was also blocked while downloading the Gradle wrapper; the approved retry downloaded Gradle 8.14 successfully.
- Leftovers: provide a local Flutter SDK and `mobile/android/local.properties` with `flutter.sdk=<absolute path>`, then run `./gradlew testDebugUnitTest`. No device or API key is required.

## R2 — DONE

- Files changed: `backend/app/safety/policy.py`, `backend/app/agent/nodes/safety.py`, `backend/tests/agent/test_agent_p8.py`.
- Tests added: exact English false-positive and true-positive cases; Tamil/Hindi payment and OTP cases; blocked Accessibility/Developer options cases; blocked directive ends rather than asks.
- Commands run: `cd backend && ruff check .` — passed. `cd backend && pytest tests/agent/test_agent_p8.py -q` — 8 passed (one pytest cache permission warning only).
- Leftovers: none.

## R1/R2 regression follow-up — DONE-UNVERIFIED

- Files changed: `backend/app/safety/policy.py`, `backend/tests/agent/test_agent_p8.py`, `mobile/android/app/src/test/kotlin/ai/saarthi/resolve/GuidanceAndOverlayTest.kt`.
- Tests added: all recipe step labels are non-blocked; bare Accessibility is non-blocked while Accessibility services and Permission grants are blocked; real Tamil `font_size_v2.json` label resolves through the Unicode tokenizer.
- Commands run: `cd backend && ruff check .` — passed. `cd backend && pytest tests/agent/test_agent_p8.py -q` — 9 passed (one pytest cache permission warning only). Android unit test remains unverified because `mobile/android/local.properties` and Flutter SDK are absent.
- Leftovers: configure `flutter.sdk` in `mobile/android/local.properties` and run `./gradlew testDebugUnitTest` to verify the Tamil regression on the Kotlin runtime.

## S1a — DONE-UNVERIFIED

- Files changed: `mobile/android/app/src/main/kotlin/ai/saarthi/session/SessionCoordinator.kt`, `mobile/android/app/src/test/kotlin/ai/saarthi/resolve/GuidanceAndOverlayTest.kt`, `audit/PORT_PLAN.md`.
- Tests added: `sessionCoordinator_turnId_invalidates_stale_in_flight_work`, `sessionCoordinator_openApp_only_launches_user_named_package`, and updated `sessionCoordinator_enforces_transitions_stale_ids_and_g6_propose_action` to verify package authorization.
- Commands run: `./gradlew.bat testDebugUnitTest --tests ai.saarthi.resolve.GuidanceAndOverlayTest` — did not complete within wait window (batch mode defers Gradle compile/test to after S3).
- Leftovers: run `cd mobile/android && ./gradlew testDebugUnitTest --tests ai.saarthi.resolve.GuidanceAndOverlayTest` once `flutter.sdk` is configured in `local.properties`.

## S1b — DONE-UNVERIFIED

- Files changed: `mobile/android/app/src/main/AndroidManifest.xml`, `mobile/android/app/src/main/kotlin/ai/saarthi/voice/VoiceTurnRouter.kt` (new), `mobile/android/app/src/main/kotlin/ai/saarthi/net/BackendClient.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/overlay/FloatingOverlayService.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/overlay/OverlayManager.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/accessibility/SaarthiAccessibilityService.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/bridge/SaarthiHostApiImpl.kt`, `mobile/lib/core/saarthi_bridge.dart`, `mobile/lib/features/conversation/chat_screen.dart`, `mobile/android/app/src/test/kotlin/ai/saarthi/voice/VoicePipelineTest.kt`.
- Tests added: `voiceTurnRouter_drops_stale_turn_transcripts_and_routes_control_commands` in `VoicePipelineTest.kt`.
- Commands run: deferred in batch mode (Kotlin compile check runs after S3; `flutter test` runs after S5).
- Leftovers: physical device mic + floating bubble + Flutter `ChatScreen` voice E2E verification.

## S3 — DONE-UNVERIFIED

- Files changed: `mobile/android/app/src/main/kotlin/ai/saarthi/accessibility/EventDebouncer.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/screen/ScreenNormalizer.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/overlay/MicBubbleView.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/accessibility/SaarthiAccessibilityService.kt`, `mobile/android/app/src/test/kotlin/ai/saarthi/screen/ScreenPerceptionTest.kt`.
- Tests added: `s3_hintText_fallback_typeSystem_redaction_and_instant_transition_gate` in `ScreenPerceptionTest.kt`.
- Commands run: `cd mobile/android && .\gradlew.bat compileDebugKotlin compileDebugUnitTestKotlin --offline` — hung with empty log (Android SDK/Gradle/flutter.sdk `local.properties` absent in sandbox, same as R1).
- Leftovers: configure `flutter.sdk` in `mobile/android/local.properties` and run `./gradlew compileDebugKotlin compileDebugUnitTestKotlin testDebugUnitTest --offline`; verify instant clear & `TYPE_SYSTEM` dialogs on a physical device.

## PROD-CONFIG — DONE-UNVERIFIED

- Files changed: `mobile/lib/core/backend_api.dart`, `mobile/android/app/build.gradle.kts`, `backend/app/api/v1/sessions.py`, `backend/app/api/v1/health.py`, `backend/tests/api/test_prod_config.py` (new), `mobile/test/backend_api_test.dart` (new).
- Tests added: `test_canned_or_fail_blocks_production`, `test_canned_or_fail_increments_counter_in_non_prod`; `mobile/test/backend_api_test.dart`.
- Commands run: `cd backend && ruff check .` — passed; `pytest tests/api/test_prod_config.py -q` — collection error `ModuleNotFoundError: No module named 'jose'`.
- Leftovers: install `python-jose` in backend env and run `pytest tests/api/test_prod_config.py`; run `flutter test test/backend_api_test.dart`.

## REDACTION — DONE-UNVERIFIED

- Files changed: `mobile/android/app/src/main/kotlin/ai/saarthi/screen/RedactedSnapshot.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/screen/Redactor.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/screen/ScreenNormalizer.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/resolve/PostconditionEvaluator.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/accessibility/SaarthiAccessibilityService.kt`, `mobile/android/app/src/test/kotlin/ai/saarthi/screen/ScreenPerceptionTest.kt`, `mobile/android/app/src/test/kotlin/ai/saarthi/resolve/GuidanceAndOverlayTest.kt`.
- Tests added: `redactor_masks_whatsapp_chat_rows_unless_matching_target_label` (`ScreenPerceptionTest.kt`), `postconditionEvaluator_checks_element_checked_state` (`GuidanceAndOverlayTest.kt`).
- Commands run: deferred in batch mode (full Gradle suite runs after S5).
- Leftovers: run `./gradlew testDebugUnitTest --offline --parallel` after S5 once `flutter.sdk` is configured in `local.properties`.

## S4 — DONE-UNVERIFIED (backend drift test DONE; Android/Dart tests deferred)

- Files changed: `scripts/generate_offline_recipes.py` (new), `mobile/android/app/src/main/assets/recipes/*.json` (generated), `mobile/lib/core/offline_recipes.g.dart` (generated), `mobile/lib/core/backend_api.dart` (deleted `_fallbackPlan`), `mobile/android/app/src/main/kotlin/ai/saarthi/task/AssetTaskRepository.kt` (new), `mobile/android/app/src/test/kotlin/ai/saarthi/task/AssetTaskRepositoryTest.kt` (new), `backend/tests/test_recipe_drift.py` (new), `mobile/test/backend_api_test.dart`.
- Tests added: `test_generated_offline_recipes_have_no_drift` (`test_recipe_drift.py`), `matches_english_and_tamil_utterances_without_backend` (`AssetTaskRepositoryTest.kt`), `offline generated recipes match WhatsApp font size and display size` (`backend_api_test.dart`).
- Commands run: `python Saarthi\scripts\generate_offline_recipes.py` — wrote 3 files; `cd backend && ruff check . && pytest tests/test_recipe_drift.py -q` — `All checks passed!`, `1 passed`.
- Leftovers: run `flutter test` and `./gradlew testDebugUnitTest --offline --parallel` after S5.

## S2 — DONE-UNVERIFIED

- Files changed: `mobile/android/app/src/main/kotlin/ai/saarthi/net/TokenStore.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/voice/WisprStreamer.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/voice/FallbackRecognizer.kt`, `mobile/android/app/src/test/kotlin/ai/saarthi/voice/VoicePipelineTest.kt`.
- Tests added: `tokenStore_refreshes_at_80_percent_and_persists_deviceJwt`, `fallbackRecognizer_encodes_valid_wav_for_l2_rest` (`VoicePipelineTest.kt`).
- Commands run: deferred in batch mode (full Gradle suite runs after S5).
- Leftovers: run `./gradlew testDebugUnitTest --offline --parallel` after S5; test live Wispr L2 REST and Android `SpeechRecognizer` L3 on device.

## S6 — DONE-UNVERIFIED

- Files changed: `mobile/android/app/src/main/kotlin/ai/saarthi/overlay/StepCardView.kt`, `mobile/android/app/src/test/kotlin/ai/saarthi/resolve/GuidanceAndOverlayTest.kt`.
- Tests added: expanded `guidedStrings_stay_single_language_and_concise` in `GuidanceAndOverlayTest.kt` to cover `listening`, `thinking`, `didntCatch`, `micOff`, `stopped`, `resumed`, `circleHint`, `circleNeedsVision`, `circleNothingFound`, `circleAsk` across `en`, `ta`, `hi`.
- Commands run: deferred in batch mode (full Gradle suite runs after S5).
- Leftovers: run `./gradlew testDebugUnitTest --offline --parallel` after S5.

## S5 — DONE-UNVERIFIED

- Files changed: `mobile/android/app/src/main/kotlin/ai/saarthi/screen/PerceptionStrategy.kt` (new), `mobile/android/app/src/test/kotlin/ai/saarthi/screen/ScreenPerceptionTest.kt`.
- Tests added: `perceptionStrategy_prefers_accessibility_and_blocks_sensitive` (`ScreenPerceptionTest.kt`).
- Commands run: full suites (`./gradlew testDebugUnitTest --offline --parallel`, `flutter test`, `cd backend && pytest`) running after S5.
- Leftovers: run `./gradlew testDebugUnitTest --offline --parallel` and `flutter test` on a machine with Android/Flutter SDKs.

## SENSITIVE-EVENT — DONE-UNVERIFIED

- Files changed: `mobile/android/app/src/main/kotlin/ai/saarthi/net/BackendClient.kt`, `mobile/android/app/src/test/kotlin/ai/saarthi/screen/ScreenPerceptionTest.kt`.
- Tests added: `backendClient_sends_sensitive_event_with_zero_elements` (`ScreenPerceptionTest.kt`).
- Commands run: deferred in batch mode (full Gradle suite runs after S5).
- Leftovers: run `./gradlew testDebugUnitTest --offline --parallel` after S5 once `flutter.sdk` is configured in `local.properties`.

## S4 — DONE-UNVERIFIED (backend drift test DONE; Android/Dart tests deferred)

- Files changed: `scripts/generate_offline_recipes.py` (new), `mobile/android/app/src/main/assets/recipes/*.json` (generated), `mobile/lib/core/offline_recipes.g.dart` (generated), `mobile/lib/core/backend_api.dart` (deleted `_fallbackPlan`), `mobile/android/app/src/main/kotlin/ai/saarthi/task/AssetTaskRepository.kt` (new), `mobile/android/app/src/test/kotlin/ai/saarthi/task/AssetTaskRepositoryTest.kt` (new), `backend/tests/test_recipe_drift.py` (new), `mobile/test/backend_api_test.dart`.
- Tests added: `test_generated_offline_recipes_have_no_drift` (`test_recipe_drift.py`), `matches_english_and_tamil_utterances_without_backend` (`AssetTaskRepositoryTest.kt`), `offline generated recipes match WhatsApp font size and display size` (`backend_api_test.dart`).
- Commands run: `python Saarthi\scripts\generate_offline_recipes.py` — wrote 3 files; `cd backend && ruff check . && pytest tests/test_recipe_drift.py -q` — `All checks passed!`, `1 passed`.
- Leftovers: run `flutter test` and `./gradlew testDebugUnitTest --offline --parallel` after S5.

## S2 — DONE-UNVERIFIED

- Files changed: `mobile/android/app/src/main/kotlin/ai/saarthi/net/TokenStore.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/voice/WisprStreamer.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/voice/FallbackRecognizer.kt`, `mobile/android/app/src/test/kotlin/ai/saarthi/voice/VoicePipelineTest.kt`.
- Tests added: `tokenStore_refreshes_at_80_percent_and_persists_deviceJwt`, `fallbackRecognizer_encodes_valid_wav_for_l2_rest` (`VoicePipelineTest.kt`).
- Commands run: deferred in batch mode (full Gradle suite runs after S5).
- Leftovers: run `./gradlew testDebugUnitTest --offline --parallel` after S5; test live Wispr L2 REST and Android `SpeechRecognizer` L3 on device.

## S6 — DONE-UNVERIFIED

- Files changed: `mobile/android/app/src/main/kotlin/ai/saarthi/overlay/StepCardView.kt`, `mobile/android/app/src/test/kotlin/ai/saarthi/resolve/GuidanceAndOverlayTest.kt`.
- Tests added: expanded `guidedStrings_stay_single_language_and_concise` in `GuidanceAndOverlayTest.kt` to cover `listening`, `thinking`, `didntCatch`, `micOff`, `stopped`, `resumed`, `circleHint`, `circleNeedsVision`, `circleNothingFound`, `circleAsk` across `en`, `ta`, `hi`.
- Commands run: deferred in batch mode (full Gradle suite runs after S5).
- Leftovers: run `./gradlew testDebugUnitTest --offline --parallel` after S5.

## S5 — DONE-UNVERIFIED

- Files changed: `mobile/android/app/src/main/kotlin/ai/saarthi/screen/PerceptionStrategy.kt` (new), `mobile/android/app/src/test/kotlin/ai/saarthi/screen/ScreenPerceptionTest.kt`.
- Tests added: `perceptionStrategy_prefers_accessibility_and_blocks_sensitive` (`ScreenPerceptionTest.kt`).
- Commands run: full suites (`./gradlew testDebugUnitTest --offline --parallel`, `flutter test`, `cd backend && pytest`) running after S5.
- Leftovers: run `./gradlew testDebugUnitTest --offline --parallel` and `flutter test` on a machine with Android/Flutter SDKs.

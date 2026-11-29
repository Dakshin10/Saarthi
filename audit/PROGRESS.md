# Build progress

## R1 — DONE-UNVERIFIED

- Files changed: `mobile/android/app/src/main/res/xml/saarthi_accessibility.xml`, `mobile/android/app/src/main/kotlin/ai/saarthi/accessibility/SaarthiAccessibilityService.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/screen/ScreenNormalizer.kt`, `mobile/android/app/src/main/kotlin/ai/saarthi/resolve/StepResolver.kt`, `mobile/android/app/src/test/kotlin/ai/saarthi/screen/ScreenPerceptionTest.kt`, `mobile/android/app/src/test/kotlin/ai/saarthi/resolve/GuidanceAndOverlayTest.kt`.
- Tests added: clickable labelled node at index 75 survives the 60-node cap; `ok` does not match `booking`; `on` does not match `notifications`.
- Commands run: `cd mobile/android && .\\gradlew.bat testDebugUnitTest --tests ai.saarthi.screen.ScreenPerceptionTest --tests ai.saarthi.resolve.GuidanceAndOverlayTest` — blocked before compilation because `mobile/android/local.properties` is absent (`flutter.sdk` is required by `settings.gradle.kts`). A prior sandboxed invocation was also blocked while downloading the Gradle wrapper; the approved retry downloaded Gradle 8.14 successfully.
- Leftovers: provide a local Flutter SDK and `mobile/android/local.properties` with `flutter.sdk=<absolute path>`, then run `./gradlew testDebugUnitTest`. No device or API key is required.

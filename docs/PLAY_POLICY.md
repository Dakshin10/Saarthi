# Google Play Accessibility Policy & Android 13+ Onboarding

## 1. Accessibility Service XML Review
File: `mobile/android/app/src/main/res/xml/saarthi_accessibility.xml`
- `android:canRetrieveWindowContent="true"` — required to read redacted UI element labels/bounds for Guided Mode spotlighting.
- `android:canTakeScreenshot="true"` — used **only** when the user explicitly opts into Layer 3 Vision Fallback (`visual_fallback = true`, default `false`) and the accessibility tree is sparse.
- `android:isAccessibilityTool` — currently **omitted** (`false` by default).

## 2. `isAccessibilityTool` Policy Analysis
Google Play restricts `isAccessibilityTool="true"` to apps whose primary core purpose is assisting users with disabilities (e.g. screen readers, switch access) and requires Play Console declaration approval.
- **Saarthi's posture:** Saarthi is an assistive voice-first Guided Mode coach for elderly and first-time smartphone users. It **never performs automated taps or remote control** (`canPerformGestures` is not requested; touch passes through to the real app).
- **Pre-submission action:** Before Play Store production submission, complete the Play Console **Accessibility API Prominent Disclosure** form and confirm with Play Policy counsel whether to declare `android:isAccessibilityTool="true"` (for cognitive/vision/motor accessibility assistance) or distribute with prominent in-app disclosure under standard Accessibility API review.

## 3. Android 13+ Sideloading "Restricted Settings" Onboarding
On Android 13+ (API 33+), APKs installed outside Google Play (sideloaded / APK testing) have Accessibility Service disabled behind **"Restricted settings"**:
1. User taps **Enable Saarthi Guide** in Onboarding.
2. If Accessibility is greyed out with *"For your security, this setting is currently unavailable"*, Saarthi instructs the user:
   - Open **Settings → Apps → Saarthi**.
   - Tap the **⋮** (three dots) menu at top-right → **Allow restricted settings**.
   - Return to **Accessibility → Installed apps → Saarthi** and turn it **On**.
3. Apps installed via Google Play Store or Internal App Sharing do **not** hit the restricted-settings lock.

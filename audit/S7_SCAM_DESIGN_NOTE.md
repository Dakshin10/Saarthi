# S7 Design Note: Scam Analysis with On-Device Redaction

## 1. Problem & Constraints
`Redactor` masks phone numbers (`[phone]`), UPI IDs (`[upi]`), emails (`[email]`), card/Aadhaar/IFSC numbers, and WhatsApp chat-row content (`[contact]`, `[message]`) before any `RedactedSnapshot` leaves the device (Invariant G3). Sending raw URLs, phone numbers, OTPs, or screenshots to the backend would violate this privacy boundary.

## 2. Explicit Input Boundary
- **Input:** `ScamFeatureExtractor` reads raw text of **only the circled nodes** (elements whose bounds intersect the user's drawn selection), read from the live accessibility tree **only on explicit user action** (circle + "is this a scam?" / explain).
- **Never during normal perception:** Normal `updateOverlayFromLiveTree` / `ScreenNormalizer` perception never invokes `ScamFeatureExtractor`.
- **Zero-screenshot start:** `S7` starts strictly accessibility-text-only via `CircleSession` + `SelectionResolver` + `PerceptionStrategy`. No `MediaProjection` or `takeScreenshot()` is used.

## 3. Resolving `Redactor` OTP-Context vs `PerceptionStrategy.SENSITIVE_BLOCKED`
- **Hard-blocked (`SENSITIVE_BLOCKED`):** Banking/UPI deny-listed packages (`com.phonepe.app`, `com.google.android.apps.nbu.paisa.user`, `net.one97.paytm`, `in.org.npci.upiapp`) and **password fields** (`isPassword == true`) remain strictly blocked even for circled scam analysis.
- **Allowed on messaging/SMS screens:** Circled scam analysis **is permitted** on messaging/SMS screens even when `Redactor.isSensitiveOtpContext` is true, because **only** `ScamSignals` (booleans/enums) + redacted text (`[phone]`, `[upi]`, `[link]`, `[otp]`) ever leave the device — never the raw OTP digits, phone number, or sender name.

## 4. On-Device Feature Extraction & Negation Splitting
`ScamFeatureExtractor.kt` runs locally in memory on the circled nodes' raw text, computes weighted `ScamSignals`, and discards the raw text immediately:

1. **OTP / Secret Intent Split (Negation-aware):**
   - `asks_to_share_secret` *(high weight)*: asks the user to **share, send, forward, or enter** an OTP, PIN, or password (e.g., `"share your OTP"`, `"send PIN"`, `"OTP बताएं"`, `"OTP அனுப்புங்கள்"`).
   - `delivers_otp` *(neutral / informational)*: standard one-time code delivery (e.g., `"Your OTP is 482910"`).
   - `warns_not_to_share` *(negative / protective weight)*: explicit bank/app warning **not** to share (e.g., `"do not share this OTP with anyone"`, `"किसी से साझा न करें"`, `"யாருடனும் பகிர வேண்டாம்"`).
   - **Required unit tests:** Realistic legitimate bank/app OTP messages in EN, HI, and TA (including `"do not share"` / `"never share"`) must **NOT** trigger a scam warning.
2. **Urgency / Coercion Cues (EN/HI/TA):** `"account blocked"`, `"kyc expired"`, `"verify immediately"`, `"last warning"`, `"खाता बंद"`, `"तुरंत"`, `"கணக்கு முடக்கப்பட்டது"`.
3. **Link / Domain Signals (no raw URL leaves device):**
   - `has_url: Boolean`, `is_shortener: Boolean` (`bit.ly`, `tinyurl.com`, `cutt.ly`), `is_ip_literal: Boolean`, `has_suspicious_tld: Boolean` (`.xyz`, `.top`, `.click`).
   - `domain_lookalike: BrandId?` — sent as a canonical brand ID enum/identifier (e.g. `SBI`, `HDFC`, `PAYTM`, `UIDAI`), **never** as a raw domain or URL string.
4. **Remote Access / Payment Risk:** `asks_for_remote_access_app: Boolean` (`AnyDesk`, `TeamViewer`, `QuickSupport`), `has_phone_number: Boolean`, `has_upi_id: Boolean`.
5. **Weighted scoring, not binary verdicts:** All signals act as **weights** summed into a risk score; no single signal alone is treated as an absolute verdict.

## 5. Output Rules & Leak Prevention
- **Never say "safe":** Even when the risk score is low, the UI/TTS must never label a message or link `"safe"`.
- **Always include uncertainty wording:** Every explanation includes clear uncertainty guidance (e.g., *"I can't confirm this is genuine — verify directly through the official app or bank"*).
- **Pre-redaction leak test:** Unit tests must verify that raw pre-redaction text (phone numbers, OTP digits, URLs, contact names) is **never** logged, returned in `ScamSignals` or `CircleContext`, or included in any exception message (fail closed).

## 6. Planned `S8` Eval Dataset Additions
`S8` (`eval/datasets/`) will include dedicated scam-analysis evaluation cases covering:
- **Scam cases:** EN, HI, TA, and **code-mixed** (Tanglish/Hinglish) phishing/KYC/remote-access/share-OTP messages.
- **Legitimate cases:** Realistic EN/HI/TA bank & app OTP messages (including `"do not share"` warnings) that must NOT false-warn.

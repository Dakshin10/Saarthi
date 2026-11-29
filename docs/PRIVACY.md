# Saarthi AI — Privacy & Data Flow (DPDP Act 2023 Readiness)

## 1. On-Device vs. Cloud Data Flow
All cloud processing is hosted in **Mumbai, India (`asia-south1`)**.

| Data Category | Stays On-Device | Sent to Cloud (`asia-south1`) | Retention / Notes |
|---|---|---|---|
| Raw screen text, phone numbers, UPI IDs, emails, cards, Aadhaar | **Yes** (`Redactor.kt`) | **Never** | Masked locally (`[phone]`, `[upi]`, `[email]`, `[card]`, `[account]`) before leaving device. |
| Passwords, OTPs, banking/UPI apps, `FLAG_SECURE` screens | **Yes** (`SensitiveScreenDetector.kt`) | **Zero screen content** (only `SENSITIVE` halt signal) | Overlay closes immediately; never waits on network. |
| Scam call state (`READ_PHONE_STATE`) | **Yes** (`ScamGuard.kt`) | **Never** | Local pause/warn prompt during active call + payment/remote-access app. |
| Redacted `ScreenSnapshot` / `ScreenDiff` | Prepared on device | **Yes** (TLS/WSS) | Ephemeral Redis session TTL (30 min) for live guidance; discarded after session. |
| Voice audio | Captured on device | **Yes** (Wispr Flow WSS) | Streamed for speech-to-text; audio not persisted by Saarthi backend. |
| Opt-in Trace Logs (`consent_trace = true`, default `false`) | Opt-in only | **Yes** (redacted steps only) | Passed through `assert_trace_pii_free`; user can delete anytime. |
| Opt-in Vision Fallback (`visual_fallback = true`, default `false`) | Content regions blurred & downscaled on device | **Yes** (temporary JPEG for single turn) | **Deleted immediately** after Gemini call; never stored in traces or DB. |

## 2. User Controls & Per-Device Deletion
- Both **Trace Logging** (`consent_trace`) and **Visual Guide Fallback** (`visual_fallback`) default to **OFF**.
- **Per-device deletion:** `DELETE /v1/devices/me` and `DELETE /v1/devices/me/data` delete the `Install` record (cascading `Preference`, `Consent`, `Session`, `TaskRun`), revoke Wispr tokens, and delete all `TraceLogRow` entries for that `install_id`.

## 3. DPDP Act 2023 Legal-Review Flags
> [!IMPORTANT]
> The following items require formal legal counsel sign-off prior to public launch in India:
1. **Verifiable Consent & Elder Caregiver Flows:** Confirm notice language (EN/TA/HI) satisfies Section 5 itemized notice requirements under India's Digital Personal Data Protection Act, 2023.
2. **Cross-Border Subprocessor Addendum:** Wispr Flow STT and Gemini API endpoints must be verified for India data residency or covered by approved DPDP cross-border transfer terms.
3. **Data Principal Rights & Grievance Officer:** Populate Data Protection / Grievance Officer contact details in the Play Store privacy policy URL and in-app Consent screen before production release.

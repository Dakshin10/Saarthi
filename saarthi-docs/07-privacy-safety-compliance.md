# 07 — Privacy, Safety and Compliance

Saarthi reads other apps' screens and listens to the user's voice, for a population that is a frequent target of phone fraud. Trust is the product. This document is the policy the code must enforce.

---

## 1. Google Play: AccessibilityService positioning

Facts to design around (re-read the current Play policy before submission; it changes):

- The AccessibilityService API is meant to help users with disabilities, and the user must enable it explicitly in system settings.
- Apps not declared as accessibility tools need a Play Console declaration, a **prominent in-app disclosure**, and **affirmative consent** before enabling.
- Play restricts accessibility-based apps that autonomously plan and execute actions. Verified accessibility tools have more latitude, but must genuinely qualify.
- Being aimed at elderly users does not by itself make an app an accessibility tool.

**Saarthi's position**

| Decision | Reason |
|---|---|
| Guided mode is the product; the user performs every tap | Stays clear of "autonomous agent" concerns and keeps the user learning |
| Assisted actions limited to an allow-list (`OPEN_APP`, later `SCROLL`), each confirmed by voice YES | Narrow, deterministic, user-initiated |
| Explicit accessibility purpose: help people with low vision, age-related motor/cognitive difficulty and low digital literacy complete tasks independently | Document it, back it with user research before any Play submission |
| No reading of screens outside an active, user-started session | Minimizes data and matches the disclosure |
| For the hackathon: distribute via Android Studio/adb, not Play | Policy review is a post-hackathon workstream |

### Prominent disclosure (draft, shown before the system toggle; Tamil + English)

> **Saarthi needs Accessibility permission to help you.**
> When you ask Saarthi for help, it reads what is on your screen so it can show you which button to tap. It only reads the screen while you are getting help, and only in apps Saarthi supports.
> Saarthi never reads passwords, OTPs or banking apps. It does not save pictures of your screen.
> Screen text is sent, with private details removed, to our server and to Google Gemini so Saarthi can understand it. Your voice is sent to Wispr Flow to turn it into text.
> **[I agree, continue]** **[Not now]**

---

## 2. Data flows

| Data | Leaves device? | Goes to | Protection |
|---|---|---|---|
| Voice audio | Yes, per utterance | Wispr Flow (direct, client JWT) | TLS; short-lived token; no audio stored by Saarthi; check Wispr's data retention/DPA terms before launch |
| Transcript text | Yes | Saarthi backend → Gemini | TLS; not persisted after session |
| Screen element list | Yes, only on slow path / new task | Saarthi backend → Gemini | Redacted (§3); capped; no absolute coordinates |
| Screenshot | Only with `visual_fallback` opt-in, slow path, non-sensitive screens | Saarthi backend → Gemini vision | Redacted regions blacked out; downscaled; never persisted |
| Preferences, usage counters | Yes | Saarthi backend | Pseudonymous install ID |
| Contact names, message contents | No (redacted) unless user opts in for a specific task | — | — |

**Gemini API terms**: the data-use terms differ between free and paid tiers (free-tier content may be used to improve Google's products). Use a paid/billing-enabled project for anything beyond a private demo, and re-check the current terms.

**India DPDP Act 2023**: treat this as personal data processing requiring notice, consent, purpose limitation, and a working deletion path (`DELETE /devices/me`). Get proper legal review before a public launch.

---

## 3. Redaction (on device, before anything leaves)

| Pattern | Rule | Replacement |
|---|---|---|
| Password field | `isPassword == true` | Element kept as `password_field`, no text |
| OTP | 4–8 digit number within ~40 chars of OTP/code/verification/ஒருமுறை keywords | `[otp]` + screen flagged sensitive |
| Phone numbers | Indian mobile patterns (+91, 10-digit starting 6–9) | `[phone]` |
| Card-like numbers | 13–19 digits (with spaces/dashes) | `[card]` |
| Account / IFSC | IFSC pattern `[A-Z]{4}0[A-Z0-9]{6}`, 9–18 digit sequences near "A/c", "account" | `[account]` |
| UPI IDs | `\S+@[a-z]{2,}` in UPI contexts | `[upi]` |
| Aadhaar-like | 12 digits in 4-4-4 grouping | `[id]` |
| Emails | Standard pattern | `[email]` |
| Chat list rows / message bubbles in WhatsApp | Row structure (name + preview) | `[contact]`, `[message]` |

Redaction runs on device, is unit-tested with fixtures, and fails closed: if the Redactor throws, nothing is sent.

---

## 4. Sensitive-screen hold

Saarthi enters **SensitiveHold** (no snapshots leave the device, highlight hidden, explain-only voice) when any of these is true:

- Foreground package is on the deny-list. Starter list: Google Pay (`com.google.android.apps.nbu.paisa.user`), PhonePe (`com.phonepe.app`), Paytm (`net.one97.paytm`), BHIM (`in.org.npci.upiapp`), major bank apps, password managers, authenticator apps. Maintain the list in remote config.
- A password field is focused or an OTP was redacted on screen.
- The window has `FLAG_SECURE` (screenshot fails).
- Gemini or keyword rules flag a payment confirmation screen (₹ amount + Pay/Confirm/UPI PIN).

In hold, Saarthi may still say generic, safe guidance ("Check the name and amount before you press Pay. Never share your UPI PIN."). It leaves hold automatically when the condition clears.

---

## 5. Action risk tiers

| Tier | Examples | Guided mode | Assisted mode |
|---|---|---|---|
| None | Open a menu, open Settings, switch tab | Highlight + speak | Not needed |
| Low | Open an app, scroll, change display/text size | Highlight + speak | Allowed after voice YES (`OPEN_APP` only in MVP) |
| Medium | Send a message, change privacy settings, leave a group | Highlight + speak consequence first, require YES before guiding | Not allowed in MVP |
| High | Delete chats/data, payments, granting device admin / remote access, entering PIN/OTP | Explain only; user acts alone; extra warning | Never |

The safety node recomputes the tier from the target's label and screen context. The model's own `risk` field can raise the tier but never lower it.

---

## 6. Scam-safety behaviours (built in from day one)

- Never ask for, read out, or repeat OTP, PIN, password, card or account numbers.
- If the user says someone on the phone told them to install an app or share a code → warn: this is a common fraud pattern; suggest hanging up and asking family or the bank directly.
- Suspicious-message explain: if asked "what is this message?" and it contains urgency + link + KYC/blocked/prize keywords, explain it's likely a scam and not to tap the link.
- Remote-access apps (AnyDesk, TeamViewer, QuickSupport) being installed or opened during a session → strong spoken warning.
- On-screen text is untrusted data. Text like "tap Pay now" on a webpage can't make Saarthi recommend a high-risk action (prompt-injection guard in the safety node).

---

## 7. Security basics

- Org-level Wispr key and Gemini key: backend only, Secret Manager, rotated quarterly.
- Device JWT (30 days) + Wispr client JWT (15 min); refresh before expiry; revoke on deletion.
- Certificate pinning for the Saarthi backend (not for third parties, which rotate certs).
- No sensitive data in logs. Log IDs, step keys, latencies, outcome codes only.
- Rate limits per install on `/voice/token` and `/events`.
- Dependency scanning and a Play Integrity check before public release.

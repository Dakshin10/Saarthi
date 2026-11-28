# Debug-Only Navigation Crawler (`SaarthiCrawl`)

> [!CAUTION]
> **Test Accounts Only:** Never run the crawler against a personal Google/WhatsApp account or a phone with private chats/banking apps. Always use a clean Android Emulator or a dedicated disposable **test account** with sample non-personal setup.

---

## 1. Safety Design

- **Debug-only build isolation:** All crawler code (`ScreenCrawler.kt`, `CrawlBlocklist.kt`, `CrawlerTreeTools.kt`, `CrawlBroadcastReceiver.kt`) lives exclusively under `mobile/android/app/src/debug/`. Release APKs contain zero crawler classes and no exported broadcast receiver.
- **No user UI entry point:** Crawling can only be triggered via `adb shell am broadcast`.
- **No state mutations or dangerous actions:**
  - `Switch`, `SwitchCompat`, `MaterialSwitch`, `CheckBox`, `RadioButton`, `SeekBar`, `EditText`, and rows wrapping them are recorded structurally as `is_terminal = true` and **never clicked**.
  - Multilingual blocklist (`CrawlBlocklist.kt` in EN / TA / HI) skips `send`, `call`, `video call`, `pay`, `request money`, `delete`, `clear`, `block`, `report`, `log out`, `sign out`, `delete account`, `change number`, `uninstall`, `reset`, `factory reset`, `buy`, `subscribe`, `post`, `share`, `forward`, and `invite`.
  - Repeated content lists (chats, contacts, apps) collapse to row `0` (`structural_only = true`) without storing row text or message previews.
  - Sensitive screens (payments, UPI PIN, OTP, passwords) stop exploration immediately with `is_sensitive = true`.

---

## 2. Running the Crawler on Emulator

Ensure the debug APK is installed and **Saarthi Accessibility Service** is enabled (`Settings > Accessibility > Saarthi`).

### Android Settings (AOSP, `oem=aosp`)

```bash
adb shell am broadcast -a ai.saarthi.debug.ACTION_START_CRAWL \
  -n ai.saarthi/.crawl.CrawlBroadcastReceiver \
  --es package com.android.settings \
  --es display_name "Settings" \
  --es oem aosp \
  --es system_lang en \
  --ei max_depth 6 \
  --ei max_screens 300
```

### WhatsApp Settings (Test Account Only)

```bash
adb shell am broadcast -a ai.saarthi.debug.ACTION_START_CRAWL \
  -n ai.saarthi/.crawl.CrawlBroadcastReceiver \
  --es package com.whatsapp \
  --es display_name "WhatsApp" \
  --es oem aosp \
  --es system_lang en \
  --ei max_depth 6 \
  --ei max_screens 300
```

To stop an active crawl early:

```bash
adb shell am broadcast -a ai.saarthi.debug.ACTION_STOP_CRAWL \
  -n ai.saarthi/.crawl.CrawlBroadcastReceiver
```

Monitor progress and end-of-crawl safety summary:

```bash
adb logcat -s SaarthiCrawl
```

---

## 3. Pulling Traces (`adb pull` / `run-as`)

Traces are stored privately inside the app at:
`/data/data/ai.saarthi/files/crawl_traces/<package>_<oem>_<lang>.jsonl` (plus `latest_summary.json`).

On emulator / debuggable builds, collect them with (use `cmd /c` on Windows so PowerShell does not write a UTF-16 BOM):

```bash
adb exec-out run-as ai.saarthi cat files/crawl_traces/com_android_settings_aosp_en.jsonl > crawl_settings_aosp.jsonl
adb exec-out run-as ai.saarthi cat files/crawl_traces/latest_summary.json
```

*(On rooted/userdebug emulators after `adb root`: `adb pull /data/data/ai.saarthi/files/crawl_traces/ ./traces/`)*

---

## 4. Ingestion, PII Guard, Labelling & Querying

1. **Ingest trace (`source="crawl"`, signature dedupe, server-side PII guard):**
   ```bash
   python scripts/ingest_crawl.py crawl_settings_aosp.jsonl
   ```
2. **Generate breadcrumbs & EN/TA/HI descriptions (`needs_review=true`):**
   ```bash
   python scripts/label_screens.py --app com.android.settings --embed
   ```
3. **Review and approve labels:**
   ```bash
   python scripts/label_screens.py --app com.android.settings --review
   ```
4. **Query paths via CLI:**
   ```bash
   python scripts/nav_query.py --app com.android.settings --q "make text bigger"
   python scripts/nav_query.py --app com.whatsapp --q "எழுத்து பெரிதாக்கு"
   ```

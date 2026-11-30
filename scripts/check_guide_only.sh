#!/usr/bin/env bash
# Guide-only gate (Guidance Engine v2, invariant #1).
#
# Saarthi highlights and speaks; the user performs every tap. Release code must never
# act on another app's UI. This fails if production Android sources (src/main and
# src/release) call any UI-driving accessibility API:
#   performAction(...)        - ACTION_CLICK / ACTION_SCROLL_* / ACTION_SET_TEXT ...
#   dispatchGesture(...)      - synthetic taps and swipes
#   performGlobalAction(...)  - GLOBAL_ACTION_BACK / HOME / RECENTS ...
#
# Debug-only tooling (src/debug, e.g. the KB screen crawler) is out of scope: it is
# never compiled into release builds.
#
# Comment lines (// ... or * ...) are ignored so the APIs can be named in docs.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_SRC="$ROOT/mobile/android/app/src"
PATTERN='\b(performAction|dispatchGesture|performGlobalAction)[[:space:]]*\('

echo "=== Guide-only gate: scanning production Android sources ==="

dirs=()
for d in "$APP_SRC/main" "$APP_SRC/release"; do
  [[ -d "$d" ]] && dirs+=("$d")
done
if [[ ${#dirs[@]} -eq 0 ]]; then
  echo "ERROR: no production source directories found under $APP_SRC" >&2
  exit 2
fi

violations="$(
  grep -rnE --include='*.kt' --include='*.java' "$PATTERN" "${dirs[@]}" \
    | grep -vE '^[^:]+:[0-9]+:[[:space:]]*(//|\*)' \
    || true
)"

if [[ -n "$violations" ]]; then
  echo "FAIL: UI-driving accessibility calls found in production code:" >&2
  echo "$violations" >&2
  echo "Saarthi is guide-only: highlight the control and let the user act." >&2
  exit 1
fi

echo "OK: no performAction / dispatchGesture / performGlobalAction in production code."

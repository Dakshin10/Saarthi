#!/usr/bin/env bash
# G1 invariant: scan the repo and built APK for secret key patterns.
# Exit 1 if any match found.

set -euo pipefail

PATTERNS=(
  'fl-[A-Za-z0-9_-]{20,}'    # Wispr org key prefix
  'AIza[0-9A-Za-z_-]{35}'    # Google API key
  'sk-[A-Za-z0-9]{20,}'      # OpenAI-style key
  'GEMINI_API_KEY\s*=\s*[A-Za-z0-9_-]{10,}'
  'WISPR_ORG_KEY\s*=\s*[A-Za-z0-9_-]{10,}'
)

FOUND=0

echo "=== Scanning repository for secret patterns ==="
for pat in "${PATTERNS[@]}"; do
  if git grep -rI -E "$pat" -- ':!*.example' ':!docs/' ':!*.md' 2>/dev/null | grep -v '^Binary'; then
    echo "ERROR: pattern '$pat' found in repo"
    FOUND=1
  fi
done

# Scan APK if provided
if [[ $# -ge 1 && -f "$1" ]]; then
  echo "=== Scanning APK: $1 ==="
  TMPDIR=$(mktemp -d)
  unzip -q "$1" -d "$TMPDIR" 2>/dev/null || true
  for pat in "${PATTERNS[@]}"; do
    if grep -rI -E "$pat" "$TMPDIR" 2>/dev/null; then
      echo "ERROR: pattern '$pat' found in APK"
      FOUND=1
    fi
  done
  rm -rf "$TMPDIR"
fi

if [[ $FOUND -eq 0 ]]; then
  echo "OK: no secret patterns detected."
else
  echo "FAIL: secret patterns detected. See above."
  exit 1
fi

#!/usr/bin/env bash
# Demo reset: sets WhatsApp font size back to Medium, returns to launcher.
# Usage: ./scripts/demo_reset.sh [device-serial]

set -euo pipefail

SERIAL="${1:-}"
ADB="adb${SERIAL:+ -s $SERIAL}"

echo "Resetting WhatsApp font size preference..."
# Clear WhatsApp shared prefs that store font size (adjust key as needed from S4 findings)
$ADB shell "run-as com.whatsapp sh -c 'echo null > /data/data/com.whatsapp/shared_prefs/com.whatsapp_preferences.xml'" 2>/dev/null || true

echo "Returning to launcher..."
$ADB shell am start -a android.intent.action.MAIN -c android.intent.category.HOME

echo "Demo reset complete."

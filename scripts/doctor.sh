#!/usr/bin/env bash
set -u

echo "=== Saarthi Doctor (Unix) ==="

echo ""
echo "[1] Docker Compose Containers"
docker compose ps || true

echo ""
echo "[2] Environment Key Check"
groq_state="missing"
if [ -n "${GROQ_API_KEY:-}" ]; then
  groq_state="set"
elif [ -f ".env" ]; then
  val="$(grep -E '^[[:space:]]*GROQ_API_KEY=' .env | head -n1 | cut -d'=' -f2- | tr -d '[:space:]')"
  if [ -n "$val" ] && [ "$val" != "ci-placeholder" ] && [ "$val" != "dev-placeholder" ]; then
    groq_state="set"
  fi
fi
echo "GROQ_API_KEY: $groq_state"

check_url() {
  local url="$1"
  python3 - "$url" <<'PY'
import sys, time, urllib.request, urllib.error
url = sys.argv[1]
t0 = time.perf_counter()
try:
    with urllib.request.urlopen(url, timeout=3) as r:
        ms = (time.perf_counter() - t0) * 1000
        print(f"{url} -> HTTP {r.status} ({ms:.1f} ms) {r.read().decode()}")
except urllib.error.HTTPError as e:
    ms = (time.perf_counter() - t0) * 1000
    print(f"{url} -> HTTP {e.code} ({ms:.1f} ms) {e.read().decode()}")
except Exception as e:
    ms = (time.perf_counter() - t0) * 1000
    print(f"{url} -> ERR ({ms:.1f} ms) {e}")
PY
}

echo ""
echo "[3] Health Endpoints"
check_url "http://127.0.0.1:8010/v1/health/live"
check_url "http://127.0.0.1:8010/v1/health/ready"

echo ""
echo "[4] ADB Devices & Reverse Tunnels"
adb devices || true
if rev="$(adb reverse --list 2>/dev/null)"; then
  if echo "$rev" | grep -q "tcp:8010"; then
    echo "adb reverse has tcp:8010 = true"
  else
    echo "adb reverse has tcp:8010 = false"
  fi
  echo "$rev"
else
  echo "adb reverse: no device connected (or adb reverse empty)"
fi

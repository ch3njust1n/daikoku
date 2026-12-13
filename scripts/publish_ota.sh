#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_DIR="$ROOT_DIR/android"
VERSION_FILE="$ANDROID_DIR/app/version.properties"
OTA_DIR="$ROOT_DIR/ota"
APK_SRC="$ANDROID_DIR/app/build/outputs/apk/debug/app-debug.apk"
SERVER_URL="${DAIKOKU_SERVER_URL:-http://127.0.0.1:8790}"

BUMP=1
NOTES=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --no-bump) BUMP=0; shift ;;
    -m|--notes) NOTES="$2"; shift 2 ;;
    *) NOTES="$1"; shift ;;
  esac
done

if [[ ! -f "$VERSION_FILE" ]]; then
  printf "versionCode=2\nversionName=1.0.2\n" > "$VERSION_FILE"
fi

CUR_CODE="$(grep -E '^versionCode=' "$VERSION_FILE" | cut -d= -f2 | tr -d '[:space:]')"
CUR_NAME="$(grep -E '^versionName=' "$VERSION_FILE" | cut -d= -f2 | tr -d '[:space:]')"
CUR_CODE="${CUR_CODE:-1}"

if [[ "$BUMP" -eq 1 ]]; then
  NEW_CODE=$((CUR_CODE + 1))
  NEW_NAME="1.0.$NEW_CODE"
  printf "versionCode=%s\nversionName=%s\n" "$NEW_CODE" "$NEW_NAME" > "$VERSION_FILE"
else
  NEW_CODE="$CUR_CODE"
  NEW_NAME="${CUR_NAME:-1.0.$NEW_CODE}"
fi

if [[ -z "$NOTES" ]]; then
  NOTES="$(git -C "$ROOT_DIR" log -1 --pretty=%s 2>/dev/null || echo "Latest Daikoku update")"
fi

echo "==> Building Daikoku Android v$NEW_NAME (build $NEW_CODE)..."
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home}"
(cd "$ANDROID_DIR" && ./gradlew testDebugUnitTest assembleDebug --offline)

mkdir -p "$OTA_DIR"
chmod 700 "$OTA_DIR"
cp "$APK_SRC" "$OTA_DIR/daikoku-latest.apk"
chmod 600 "$OTA_DIR/daikoku-latest.apk"

SHA256="$(shasum -a 256 "$OTA_DIR/daikoku-latest.apk" | awk '{print $1}')"
SIZE_BYTES="$(stat -f%z "$OTA_DIR/daikoku-latest.apk")"
BUILT_AT="$(date '+%Y-%m-%d %H:%M')"

/opt/homebrew/bin/python3 - "$OTA_DIR/latest.json" "$NEW_CODE" "$NEW_NAME" "$SHA256" "$SIZE_BYTES" "$BUILT_AT" "$NOTES" <<'PY'
import json, sys
out, code, name, sha, size, built, notes = sys.argv[1:]
with open(out, "w", encoding="utf-8") as fh:
    json.dump({
        "version_code": int(code),
        "version_name": name,
        "sha256": sha,
        "size_bytes": int(size),
        "built_at": built,
        "release_notes": notes,
    }, fh, indent=2)
PY
chmod 600 "$OTA_DIR/latest.json"

echo "==> Published OTA APK v$NEW_NAME (build $NEW_CODE, ${SIZE_BYTES} bytes, sha256=${SHA256:0:12}...)"
curl -s -X POST "$SERVER_URL/api/ota/notify" -H "Content-Type: application/json" -d '{}' >/dev/null 2>&1 || true
echo "==> Live OTA notification sent to connected Daikoku mobile clients!"

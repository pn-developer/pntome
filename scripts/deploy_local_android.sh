#!/usr/bin/env bash
# deploy_local_android.sh — build the debug APK of PNTome and install it on the phone over adb.
#
# Usage (same result from the repo root, PNTome/ or scripts/; PNTome/deploy_local_android.sh is a symlink):
#   scripts/deploy_local_android.sh
#
# Configuration: <repo root>/.env  (PHONE_ADB_SERIAL, PHONE_APK_PATH, PHONE_APP_ID,
# PHONE_MAIN_ACTIVITY, PHONE_LAUNCH; see .env.example). Without PHONE_ADB_SERIAL the first
# connected device is used.
set -euo pipefail
# shellcheck source=lib/env.sh
source "$(dirname "$(readlink -f "${BASH_SOURCE[0]}")")/lib/env.sh"
GREEN='\033[0;32m'
RED='\033[0;31m'
YELLOW='\033[1;33m'
NC='\033[0m'
die() { echo -e "${RED}$SCRIPT_NAME: $*${NC}" >&2; exit 1; }

load_env
echo -e "${GREEN}==> Loaded $ENV_FILE${NC}"
command -v adb >/dev/null 2>&1 || die "adb not found (sudo apt install adb)"

echo -e "${GREEN}==> Verifying device connection...${NC}"
CONNECTED_DEVICES="$(adb devices | grep -w "device" | awk '{print $1}' || true)"
[ -n "$CONNECTED_DEVICES" ] || die "no Android device or emulator connected via ADB."

if [ -n "${PHONE_ADB_SERIAL:-}" ]; then
  if echo "$CONNECTED_DEVICES" | grep -qx "$PHONE_ADB_SERIAL"; then
    TARGET="$PHONE_ADB_SERIAL"
    echo -e "${GREEN}Found target device: $TARGET${NC}"
  else
    echo -e "Currently connected devices:"; adb devices
    die "configured PHONE_ADB_SERIAL '$PHONE_ADB_SERIAL' was not found or is unauthorized."
  fi
else
  TARGET="$(echo "$CONNECTED_DEVICES" | head -n 1)"
  echo -e "${YELLOW}No PHONE_ADB_SERIAL in $ENV_FILE. Auto-selected device: $TARGET${NC}"
fi

cd "$REPO_ROOT/PNTome"
echo -e "${GREEN}==> Building debug APK with Gradle...${NC}"
./gradlew assembleDebug
APK_PATH="${PHONE_APK_PATH:-app/build/outputs/apk/debug/PNTome-debug.apk}"
[ -f "$APK_PATH" ] || die "APK build failed or output not found at PNTome/$APK_PATH"

echo -e "${GREEN}==> Installing APK to device...${NC}"
adb -s "$TARGET" install -r "$APK_PATH"

if [ -n "${PHONE_LAUNCH:-}" ] && [ -n "${PHONE_APP_ID:-}" ]; then
  ACTIVITY="${PHONE_APP_ID}/${PHONE_MAIN_ACTIVITY:-.MainActivity}"
  echo -e "${GREEN}==> Launching $ACTIVITY...${NC}"
  adb -s "$TARGET" shell am start -n "$ACTIVITY" || true
fi
echo -e "${GREEN}==> Success! App deployed successfully.${NC}"

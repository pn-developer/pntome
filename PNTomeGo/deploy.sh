#!/usr/bin/env bash
# deploy.sh — build a DEBUG PNTomeGo .prg and sideload it to a watch connected over MTP (KDE).
#
# Steps:
#   1. ./build.sh --debug <device>  -> build/PNTomeGo-<device>.prg
#   2. Create the empty log file GARMIN/APPS/LOGS/PNTOMEGO-<DEVICE>.txt on the watch if it is
#      missing (the watch only writes println output to a log file that already exists; MTP
#      rejects the uppercase .TXT suffix, so the suffix is lowercase).
#   3. Copy the .prg into GARMIN/APPS/. The watch installs it and removes the .prg itself, so the
#      file is not expected to stay there.
#
# Usage:
#   ./deploy.sh [device]        build + deploy (device default: fenix6spro)
#   ./deploy.sh --log [device]  print the watch log file and exit (no build)
#
# Requires kioclient5 (KDE) and a watch mounted by KDE's MTP handler (mtp:/).
#
# Env overrides:
#   MTP_DEVICE   MTP device name as shown in `kioclient5 ls mtp:/` (default: the first one)
#   MTP_STORAGE  storage name under the device (default: the first one, usually "Primary")
set -euo pipefail
cd "$(dirname "$0")"

die() { echo "deploy.sh: $*" >&2; exit 1; }

SHOW_LOG=0 
POSITIONAL=()
for arg in "$@"; do
  case "$arg" in
    --log) SHOW_LOG=1 ;;
    -h|--help) sed -n '2,/^set -euo/p' "$0" | sed '$d'; exit 0 ;;
    -*) die "unknown option $arg" ;;
    *) POSITIONAL+=("$arg") ;;
  esac
done
DEVICE="${POSITIONAL[0]:-fenix6spro}"
PRG="build/PNTomeGo-${DEVICE}.prg"
LOG_NAME="PNTOMEGO-${DEVICE^^}.txt"

command -v kioclient5 >/dev/null 2>&1 || die "kioclient5 not found (KDE kio client)"
KIO=(kioclient5 --noninteractive --platform offscreen)

# First real entry of an MTP directory listing (skips ".").
first_entry() {
  "${KIO[@]}" ls "$1" 2>/dev/null | grep -v -x '\.' | head -n 1
}

# The watch, its storage and GARMIN/APPS (the watch reports it as "Apps"; match case-insensitively).
MTP_DEVICE="${MTP_DEVICE:-$(first_entry "mtp:/")}"
[ -n "$MTP_DEVICE" ] || die "no MTP device found. Connect the watch and open it once in Dolphin."
MTP_STORAGE="${MTP_STORAGE:-$(first_entry "mtp:/${MTP_DEVICE}")}"
[ -n "$MTP_STORAGE" ] || die "no storage found on MTP device '$MTP_DEVICE' (is the watch unlocked?)"
GARMIN="mtp:/${MTP_DEVICE}/${MTP_STORAGE}/GARMIN"
APPS_NAME="$("${KIO[@]}" ls "$GARMIN" 2>/dev/null | grep -i -x 'apps' | head -n 1 || true)"
[ -n "$APPS_NAME" ] || die "GARMIN/APPS not found under $GARMIN"
APPS="${GARMIN}/${APPS_NAME}"
LOGS="${APPS}/LOGS"
LOG_URL="${LOGS}/${LOG_NAME}"

if [ "$SHOW_LOG" = 1 ]; then
  "${KIO[@]}" cat "$LOG_URL" || die "cannot read $LOG_URL"
  exit 0
fi

echo "== build (debug, $DEVICE)"
./build.sh --debug "$DEVICE"
[ -f "$PRG" ] || die "build did not produce $PRG"

echo "== watch: $MTP_DEVICE ($MTP_STORAGE)"
if ! "${KIO[@]}" ls "$APPS" 2>/dev/null | grep -q -x 'LOGS'; then
  echo "   creating LOGS/"
  "${KIO[@]}" mkdir "$LOGS" || die "cannot create $LOGS"
fi
if "${KIO[@]}" ls "$LOGS" 2>/dev/null | grep -q -x "$LOG_NAME"; then
  echo "   log file exists: LOGS/$LOG_NAME"
else
  echo "   creating log file: LOGS/$LOG_NAME"
  TMP_DIR="$(mktemp -d)"
  trap 'rm -rf "$TMP_DIR"' EXIT
  : > "$TMP_DIR/$LOG_NAME"
  "${KIO[@]}" copy "file://$TMP_DIR/$LOG_NAME" "$LOG_URL" || die "cannot create $LOG_URL"
fi

echo "   copying $(basename "$PRG") -> GARMIN/${APPS_NAME}/"
"${KIO[@]}" --overwrite copy "file://$PWD/$PRG" "${APPS}/$(basename "$PRG")" \
  || die "copy of $PRG failed"

echo "== done. Disconnect the watch to let it install the app."
echo "   Read the log later with: ./deploy.sh --log $DEVICE"

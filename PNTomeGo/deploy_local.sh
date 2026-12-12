#!/usr/bin/env bash
# deploy_local.sh — build a DEBUG PNTomeGo .prg and sideload it to your own watch(es) connected
# over MTP (KDE).
#
# Your watches are listed in PNTomeGo/.env (not committed):
#
#   LOCAL_FENIX_MODELS="fenix6spro=fenix 6S Pro;fenix8solar51mm=fenix 8 - 51mm"
#
#   Entries are separated by ";". Each entry is <Connect IQ device id>=<MTP device name>.
#   The MTP name is what `kioclient5 ls mtp:/` prints for the connected watch.
#
# For every watch that is mounted over MTP AND listed in LOCAL_FENIX_MODELS, the script asks
# [y/n] and then:
#   1. ./build.sh --debug <device id>  -> build/PNTomeGo-<device id>.prg
#   2. creates GARMIN/APPS/LOGS/PNTOMEGO-<DEVICE ID>.txt if it is missing (the watch only writes
#      println output to a log file that already exists; MTP rejects the uppercase .TXT suffix);
#   3. copies the .prg into GARMIN/APPS/. The watch installs it and removes the .prg itself.
# With no watch mounted, it prints a message and exits 0.
#
# Usage:
#   ./deploy_local.sh           build + deploy to the mounted watch(es), asking for each
#   ./deploy_local.sh -y        same, without asking
#   ./deploy_local.sh --log     print the log file of each mounted watch (no build)
#
# Requires kioclient5 (KDE) and a watch mounted by KDE's MTP handler (mtp:/).
set -euo pipefail
cd "$(dirname "$0")"

GREEN='\033[0;32m'
RED='\033[0;31m'
YELLOW='\033[1;33m'
NC='\033[0m'
info() { echo -e "${GREEN}==> $*${NC}"; }
warn() { echo -e "${YELLOW}$*${NC}"; }
die() { echo -e "${RED}deploy_local.sh: $*${NC}" >&2; exit 1; }

SHOW_LOG=0
ASSUME_YES=0
for arg in "$@"; do
  case "$arg" in
    --log) SHOW_LOG=1 ;;
    -y|--yes) ASSUME_YES=1 ;;
    -h|--help) sed -n '2,/^set -euo/p' "$0" | sed '$d'; exit 0 ;;
    *) die "unknown argument $arg (see --help)" ;;
  esac
done

ENV_FILE=".env"
[ -f "$ENV_FILE" ] || die "$ENV_FILE not found. Create it with, for example:
  LOCAL_FENIX_MODELS=\"fenix6spro=fenix 6S Pro;fenix8solar51mm=fenix 8 - 51mm\""
set -a
# shellcheck source=/dev/null
source "$ENV_FILE"
set +a
[ -n "${LOCAL_FENIX_MODELS:-}" ] || die "LOCAL_FENIX_MODELS is not set in $ENV_FILE"

command -v kioclient5 >/dev/null 2>&1 || die "kioclient5 not found (KDE kio client)"
KIO=(kioclient5 --noninteractive --platform offscreen)

# Directory listing without the "." entry. Empty output when the URL can't be listed.
mtp_ls() {
  timeout 30 "${KIO[@]}" ls "$1" 2>/dev/null | grep -v -x -e '\.' -e '' || true
}

# Device id configured for an MTP device name, or empty when the watch is not in the list.
device_id_for() {
  local mtp_name="$1" entry
  local IFS=';'
  for entry in $LOCAL_FENIX_MODELS; do
    entry="${entry#"${entry%%[![:space:]]*}"}"   # trim leading spaces
    if [ "${entry#*=}" = "$mtp_name" ]; then
      echo "${entry%%=*}"
      return
    fi
  done
}

ask() {
  [ "$ASSUME_YES" = 1 ] && return 0
  local reply
  read -r -p "$1 [y/n] " reply
  [[ "$reply" =~ ^[Yy]$ ]]
}

# Deploy (or show the log of) one watch. Arguments: MTP name, device id.
handle_watch() {
  local mtp_name="$1" device="$2"
  local storage garmin apps_name apps logs log_name log_url prg
  storage="$(mtp_ls "mtp:/${mtp_name}" | head -n 1)"
  [ -n "$storage" ] || { warn "  '$mtp_name': no storage visible (is the watch unlocked?), skipped"; return; }
  garmin="mtp:/${mtp_name}/${storage}/GARMIN"
  # The watch reports GARMIN/APPS as "Apps"; match case-insensitively.
  apps_name="$(mtp_ls "$garmin" | grep -i -x 'apps' | head -n 1 || true)"
  [ -n "$apps_name" ] || { warn "  '$mtp_name': GARMIN/APPS not found, skipped"; return; }
  apps="${garmin}/${apps_name}"
  logs="${apps}/LOGS"
  log_name="PNTOMEGO-${device^^}.txt"
  log_url="${logs}/${log_name}"

  if [ "$SHOW_LOG" = 1 ]; then
    info "log of $mtp_name ($device): LOGS/$log_name"
    timeout 60 "${KIO[@]}" cat "$log_url" || warn "  cannot read $log_url"
    return
  fi

  ask "Deploy debug build for $device to '$mtp_name'?" || { warn "  skipped $mtp_name"; return; }

  info "build (debug, $device)"
  prg="build/PNTomeGo-${device}.prg"
  ./build.sh --debug "$device"
  [ -f "$prg" ] || die "build did not produce $prg"

  info "deploy to $mtp_name ($storage)"
  if ! mtp_ls "$apps" | grep -q -x 'LOGS'; then
    echo "   creating LOGS/"
    "${KIO[@]}" mkdir "$logs" || die "cannot create $logs"
  fi
  if mtp_ls "$logs" | grep -q -x "$log_name"; then
    echo "   log file exists: LOGS/$log_name"
  else
    echo "   creating log file: LOGS/$log_name"
    local tmp_dir
    tmp_dir="$(mktemp -d)"
    : > "$tmp_dir/$log_name"
    "${KIO[@]}" copy "file://$tmp_dir/$log_name" "$log_url" || { rm -rf "$tmp_dir"; die "cannot create $log_url"; }
    rm -rf "$tmp_dir"
  fi
  echo "   copying $(basename "$prg") -> GARMIN/${apps_name}/"
  "${KIO[@]}" --overwrite copy "file://$PWD/$prg" "${apps}/$(basename "$prg")" \
    || die "copy of $prg failed"
  info "done: disconnect '$mtp_name' to let it install the app. Read the log later with ./deploy_local.sh --log"
}

mapfile -t MOUNTED < <(mtp_ls "mtp:/")
if [ "${#MOUNTED[@]}" -eq 0 ]; then
  warn "No device is mounted over MTP. Connect a watch (and open it once in Dolphin if needed)."
  exit 0
fi

FOUND=0
for mtp_name in "${MOUNTED[@]}"; do
  device="$(device_id_for "$mtp_name")"
  if [ -z "$device" ]; then
    warn "MTP device '$mtp_name' is not in LOCAL_FENIX_MODELS, ignored"
    continue
  fi
  FOUND=1
  echo "Found watch '$mtp_name' -> $device"
  handle_watch "$mtp_name" "$device"
done

if [ "$FOUND" = 0 ]; then
  warn "None of the mounted MTP devices is listed in LOCAL_FENIX_MODELS ($ENV_FILE). Nothing to do."
fi

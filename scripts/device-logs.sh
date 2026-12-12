#!/usr/bin/env bash
# device-logs.sh — capture app version + logs from the phone (adb) and/or the watch (MTP file),
# and store them together with the local git state, so a log can be tied to one investigation.
#
# Usage:
#   scripts/device-logs.sh phone|watch|all [--tag NAME] [--full] [--clear]
#   scripts/device-logs.sh list                  # captures made so far, newest last
#   scripts/device-logs.sh -h
#
#   --tag NAME  investigation label (e.g. "sync-hang"); stored in meta.txt and the directory name.
#   --full      phone: keep the whole logcat instead of only PNTome lines.
#   --clear     phone: `adb logcat -c` after capturing (next capture then covers only new events).
#
# Works the same from the repo root, PNTome/, PNTomeGo/ or scripts/ (the first two hold symlinks).
# Configuration: <repo root>/.env (git-ignored, see .env.example)
#   PHONE_ADB_SERIAL=R58M12345      # `adb devices`; optional when exactly one device is attached
#   PHONE_APP_ID=dev.pntome.app     # optional, this is the default
#   LOCAL_FENIX_MODELS="fenix6spro=fenix 6S Pro;fenix8solar51mm=fenix 8 - 51mm"
#                                   # "<Connect IQ device id>=<MTP name>" (see `kioclient5 ls mtp:/`);
#                                   # every listed watch that is mounted is captured
#
# Output: out/device-logs/<UTC timestamp>-<target>[-<tag>]/   (watch target: watch-<device id>)
#   meta.txt   key=value: target, captured_at, tag, git_commit, git_branch, git_dirty,
#              app_version, app_commit, device, ...
#   log.txt    the log
# plus a symlink out/device-logs/latest-<target> to the newest capture, e.g. latest-watch-fenix6spro.
#
# app_version/app_commit are what the DEVICE reports. git_commit is the local HEAD when the log was
# captured; compare them (the watch prints "onStart v<ver> (<commit>)"). The phone app has no
# embedded commit, so for the phone git_commit is only the checkout at capture time.
set -euo pipefail

# shellcheck source=lib/env.sh
source "$(dirname "$(readlink -f "${BASH_SOURCE[0]}")")/lib/env.sh"
ROOT="$REPO_ROOT"
OUT_ROOT="$OUT_DIR/device-logs"
die() { echo "device-logs.sh: $*" >&2; exit 1; }
usage() { sed -n '2,/^set -euo/p' "$0" | sed '$d' | sed 's/^# \{0,1\}//'; }

TARGET="" TAG="" FULL=0 CLEAR=0
while [ $# -gt 0 ]; do
  case "$1" in
    phone|watch|all|list) TARGET="$1" ;;
    --tag) [ $# -ge 2 ] || die "--tag needs a value"; TAG="$2"; shift ;;
    --full) FULL=1 ;;
    --clear) CLEAR=1 ;;
    -h|--help) usage; exit 0 ;;
    *) die "unknown argument: $1 (see --help)" ;;
  esac
  shift
done
[ -n "$TARGET" ] || { usage; exit 1; }

if [ "$TARGET" = list ]; then
  [ -d "$OUT_ROOT" ] || { echo "no captures yet"; exit 0; }
  for m in "$OUT_ROOT"/*/meta.txt; do
    [ -f "$m" ] || continue
    d="$(dirname "$m")"
    [ -L "$d" ] && continue
    printf '%s  %s\n' "$(basename "$d")" "$(grep -E '^(app_version|app_commit|git_commit|git_dirty)=' "$m" | tr '\n' ' ')"
  done
  exit 0
fi

# Tags go into directory names and meta.txt: allow only safe characters.
if [ -n "$TAG" ] && ! [[ $TAG =~ ^[A-Za-z0-9._-]+$ ]]; then
  die "--tag may only contain letters, digits, '.', '_' and '-'"
fi

load_env
PHONE_APP_ID="${PHONE_APP_ID:-dev.pntome.app}"
# shellcheck source=lib/watch.sh
source "$REPO_ROOT/scripts/lib/watch.sh"

GIT_COMMIT="$(git -C "$ROOT" rev-parse --short HEAD 2>/dev/null)" || GIT_COMMIT=unknown
GIT_BRANCH="$(git -C "$ROOT" rev-parse --abbrev-ref HEAD 2>/dev/null)" || GIT_BRANCH=unknown
if [ -n "$(git -C "$ROOT" status --porcelain 2>/dev/null)" ]; then GIT_DIRTY=yes; else GIT_DIRTY=no; fi
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"

# new_capture <target>: creates the directory, sets CAP_DIR.
new_capture() {
  CAP_DIR="$OUT_ROOT/$STAMP-$1${TAG:+-$TAG}"
  mkdir -p "$CAP_DIR"
}
# write_meta <target> key=value...: common fields first, then the target-specific ones.
write_meta() {
  local target="$1"; shift
  {
    echo "target=$target"
    echo "captured_at=$STAMP"
    echo "tag=$TAG"
    echo "git_commit=$GIT_COMMIT"
    echo "git_branch=$GIT_BRANCH"
    echo "git_dirty=$GIT_DIRTY"
    printf '%s\n' "$@"
  } > "$CAP_DIR/meta.txt"
  ln -sfn "$(basename "$CAP_DIR")" "$OUT_ROOT/latest-$target"
  echo "$target: $CAP_DIR"
  sed 's/^/  /' "$CAP_DIR/meta.txt"
}

capture_phone() {
  command -v adb >/dev/null 2>&1 || die "adb not found. Install it with: sudo apt install adb"
  local adb=(adb)
  [ -n "${PHONE_ADB_SERIAL:-}" ] && adb=(adb -s "$PHONE_ADB_SERIAL")
  local state
  state="$("${adb[@]}" get-state 2>&1 || true)"
  [ "$state" = device ] || die "phone not reachable over adb (${PHONE_ADB_SERIAL:-no serial set}): $state"

  local pkg ver code updated
  pkg="$("${adb[@]}" shell dumpsys package "$PHONE_APP_ID" | tr -d '\r')"
  ver="$(grep -m1 'versionName=' <<<"$pkg" | sed 's/.*versionName=//' || true)"
  code="$(grep -m1 'versionCode=' <<<"$pkg" | sed 's/.*versionCode=\([0-9]*\).*/\1/' || true)"
  updated="$(grep -m1 'lastUpdateTime=' <<<"$pkg" | sed 's/.*lastUpdateTime=//' || true)"
  [ -n "$ver" ] || die "$PHONE_APP_ID is not installed on the phone"

  new_capture phone
  local raw="$CAP_DIR/logcat-full.tmp"
  "${adb[@]}" logcat -d -v threadtime | tr -d '\r' > "$raw"
  if [ "$FULL" = 1 ]; then mv "$raw" "$CAP_DIR/log.txt"
  else grep -E 'PNTome|dev\.pntome' "$raw" > "$CAP_DIR/log.txt" || true; rm -f "$raw"; fi
  [ "$CLEAR" = 1 ] && "${adb[@]}" logcat -c
  write_meta phone \
    "device=${PHONE_ADB_SERIAL:-default}" \
    "app_id=$PHONE_APP_ID" \
    "app_version=$ver" \
    "app_version_code=$code" \
    "app_last_update=$updated" \
    "app_commit=unknown (phone app does not embed one)" \
    "log_lines=$(wc -l < "$CAP_DIR/log.txt")"
}

capture_watch() {
  require_watch_tools
  local matches=() entry
  mapfile -t matches < <(matched_watches)
  [ "${#matches[@]}" -gt 0 ] || die "no mounted MTP watch from LOCAL_FENIX_MODELS ($ENV_FILE) found (connected and unlocked?)"
  local failed=0
  for entry in "${matches[@]}"; do
    capture_one_watch "${entry%%|*}" "${entry#*|}" || failed=1
  done
  return "$failed"
}

# capture_one_watch <MTP name> <device id>
capture_one_watch() {
  local mtp_name="$1" device="$2" apps log_name line ver commit
  apps="$(watch_apps_url "$mtp_name")"
  [ -n "$apps" ] || { echo "device-logs.sh: skipped '$mtp_name'" >&2; return 1; }
  log_name="PNTOMEGO-${device^^}.txt"

  new_capture "watch-$device"
  if ! timeout 60 "${KIO[@]}" cat "$apps/LOGS/$log_name" 2>/dev/null | tr -d '\r' > "$CAP_DIR/log.txt" \
     || [ ! -s "$CAP_DIR/log.txt" ]; then
    rm -rf "$CAP_DIR"
    echo "device-logs.sh: cannot read LOGS/$log_name on '$mtp_name' (deploy a debug build with scripts/deploy_local_fenix.sh first)" >&2
    return 1
  fi

  # The app logs "APP: onStart v<semver> (<commit>)[ dbg]" at every start; take the latest.
  line="$(grep -E 'onStart v[0-9]' "$CAP_DIR/log.txt" | tail -n 1 || true)"
  ver="$(sed -n 's/.*onStart v\([^ ]*\) (.*/\1/p' <<<"$line")"
  commit="$(sed -n 's/.*onStart v[^ ]* (\([^)]*\)).*/\1/p' <<<"$line")"
  write_meta "watch-$device" \
    "device=$mtp_name ($device)" \
    "app_version=${ver:-unknown (no onStart line in log)}" \
    "app_commit=${commit:-unknown}" \
    "log_lines=$(wc -l < "$CAP_DIR/log.txt")"
  if [ -n "$commit" ] && [ "$commit" != "$GIT_COMMIT" ]; then
    echo "  note: watch build commit ($commit) differs from local HEAD ($GIT_COMMIT)"
  fi
  return 0
}

rc=0
case "$TARGET" in
  phone) capture_phone ;;
  watch) capture_watch ;;
  all)
    # Separate processes keep `set -e` active in each and let one unreachable device not hide the other.
    args=(); [ -n "$TAG" ] && args+=(--tag "$TAG"); [ "$FULL" = 1 ] && args+=(--full); [ "$CLEAR" = 1 ] && args+=(--clear)
    "$0" phone "${args[@]}" || rc=1
    "$0" watch "${args[@]}" || rc=1
    ;;
esac
exit "$rc"

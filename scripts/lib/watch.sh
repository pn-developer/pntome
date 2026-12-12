#!/usr/bin/env bash
# watch.sh — MTP helpers shared by deploy_local_fenix.sh and device-logs.sh. Source it after env.sh and
# load_env. The only watch configuration is LOCAL_FENIX_MODELS in the root .env:
#   "<Connect IQ device id>=<MTP device name>;..."
# A watch is "matched" when it is mounted over MTP and its MTP name is in that list.

KIO=(kioclient5 --noninteractive --platform offscreen)

require_watch_tools() {
  [ -n "${LOCAL_FENIX_MODELS:-}" ] || { echo "$SCRIPT_NAME: LOCAL_FENIX_MODELS is not set in $ENV_FILE" >&2; exit 1; }
  command -v kioclient5 >/dev/null 2>&1 || { echo "$SCRIPT_NAME: kioclient5 not found (KDE kio client)" >&2; exit 1; }
}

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

# GARMIN/APPS URL of a mounted watch (stdout), or empty (reason on stderr). Arguments: MTP name.
watch_apps_url() {
  local mtp_name="$1" storage apps_name
  storage="$(mtp_ls "mtp:/${mtp_name}" | head -n 1)"
  [ -n "$storage" ] || { echo "'$mtp_name': no storage visible (is the watch unlocked?)" >&2; return 0; }
  # The watch reports GARMIN/APPS as "Apps"; match case-insensitively.
  apps_name="$(mtp_ls "mtp:/${mtp_name}/${storage}/GARMIN" | grep -i -x 'apps' | head -n 1 || true)"
  [ -n "$apps_name" ] || { echo "'$mtp_name': GARMIN/APPS not found" >&2; return 0; }
  echo "mtp:/${mtp_name}/${storage}/GARMIN/${apps_name}"
}

# Prints "<mtp name>|<device id>" for every mounted watch that is in LOCAL_FENIX_MODELS.
matched_watches() {
  local mtp_name device
  while IFS= read -r mtp_name; do
    [ -n "$mtp_name" ] || continue
    device="$(device_id_for "$mtp_name")"
    [ -n "$device" ] && echo "${mtp_name}|${device}"
  done < <(mtp_ls "mtp:/")
  return 0
}

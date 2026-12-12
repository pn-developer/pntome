#!/usr/bin/env bash
# env.sh — shared by the local device scripts (deploy_local_android.sh, deploy_local_fenix.sh, device-logs.sh...).
# Source it, do not execute it. Gives every script the same behaviour whatever the working
# directory is and whether it was started from scripts/ or through a symlink in PNTome/PNTomeGo:
#
#   REPO_ROOT   absolute repo root (found from the real location of this file)
#   ENV_FILE    $REPO_ROOT/.env, the only local configuration file (git-ignored)
#   OUT_DIR     $REPO_ROOT/out, the only output directory (git-ignored)
#   load_env    sources ENV_FILE (exported); exits when it is missing
_ENV_LIB_DIR="$(cd "$(dirname "$(readlink -f "${BASH_SOURCE[0]}")")" && pwd)"
REPO_ROOT="$(cd "$_ENV_LIB_DIR/../.." && pwd)"
ENV_FILE="$REPO_ROOT/.env"
OUT_DIR="$REPO_ROOT/out"
SCRIPT_NAME="$(basename "$0")"

load_env() {
  if [ ! -f "$ENV_FILE" ]; then
    echo "$SCRIPT_NAME: $ENV_FILE not found. Copy $REPO_ROOT/.env.example to .env and edit it." >&2
    exit 1
  fi
  set -a
  # shellcheck source=/dev/null
  source "$ENV_FILE"
  set +a
}

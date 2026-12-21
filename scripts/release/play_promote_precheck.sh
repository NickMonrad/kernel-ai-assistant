#!/usr/bin/env bash
# Read-only pre-check for a Play promotion. Runs in play-promote.yml before Gradle.
#
# gradle-play-publisher 4.1.1 does not check --version-code: it overwrites the versionCodes on the
# source track's releases and Play accepts any uploaded code. This script reads Play's state and
# refuses a request that would move the wrong build. It makes no edit and sends no change: it opens
# an edit only to read the track, then deletes that edit.
#
# Usage: play_promote_precheck.sh <action> <version_code> [user_fraction] [rollout]
#   Needs PLAY_ACCESS_TOKEN in the environment (the OAuth access token from the Google auth step,
#   obtained by Workload Identity Federation; no key file is read here). Needs curl and python3.
#   PLAY_PACKAGE overrides the package (default ai.jandal.assistant).
#
# Sourced by test_play_promote_plan.sh for the pure function check_promotion, which needs no
# credentials and no network.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PLAY_PACKAGE="${PLAY_PACKAGE:-ai.jandal.assistant}"
API="https://androidpublisher.googleapis.com/androidpublisher/v3/applications/$PLAY_PACKAGE"

# Globals so the EXIT trap can see them after the functions that set them have returned.
WORK=""
EDIT_ID=""

fail() {
  echo "::error::$*" >&2
  exit 1
}

cleanup() {
  if [ -n "$EDIT_ID" ] && [ -n "${PLAY_ACCESS_TOKEN:-}" ]; then
    curl -sS -o /dev/null -X DELETE -H "Authorization: Bearer $PLAY_ACCESS_TOKEN" \
      "$API/edits/$EDIT_ID" || true
  fi
  if [ -n "$WORK" ]; then
    rm -rf "$WORK"
  fi
}

# check_promotion <action> <version_code> <user_fraction> <from_track_json> [production_track_json] [rollout]
# Pure JSON check. Returns 0 if the request matches Play's state, 1 with an ::error:: line otherwise.
# Track JSON is the Play tracks.get response: {"releases":[{"status","versionCodes":["12"],"userFraction"}]}.
check_promotion() {
  local action="$1" vc="$2" fraction="$3" from_json="$4" prod_json="${5:-}" rollout="${6:-}"
  python3 - "$action" "$vc" "$fraction" "$from_json" "$prod_json" "$rollout" <<'PY'
import json, sys

action, vc, fraction, from_path, prod_path, rollout = sys.argv[1:7]
vc = int(vc)
rollout = rollout or "staged"

def load(path):
    if not path:
        return {"releases": []}
    with open(path, encoding="utf-8") as f:
        return json.load(f)

def releases(track):
    return track.get("releases") or []

def codes(release):
    return [int(c) for c in (release.get("versionCodes") or [])]

def holders(track):
    return [r for r in releases(track) if vc in codes(r)]

def highest(track):
    all_codes = [c for r in releases(track) for c in codes(r)]
    return max(all_codes) if all_codes else None

def fail(msg):
    print(f"::error::{msg}", file=sys.stderr)
    sys.exit(1)

src = load(from_path)
prod = load(prod_path)

if action == "promote-production":
    top = highest(src)
    if top != vc:
        fail(f"versionCode {vc} is not the highest on the source track (highest is {top}). Refusing to promote.")
    if rollout == "full" and highest(prod) is not None:
        fail("A full rollout is only for the first production release. Production already has a release; use a staged rollout.")
    ptop = highest(prod)
    if ptop is not None and vc <= ptop:
        fail(f"versionCode {vc} is not above production's highest ({ptop}). Refusing to promote it again.")
    running = [r for r in releases(prod) if r.get("status") == "inProgress"]
    if running:
        fail("A production rollout is already in progress. Finish it (rollout-complete) or halt it before starting another.")
    print(f"precheck ok: {action} of versionCode {vc} ({rollout}) matches the source track")
    sys.exit(0)

if action == "rollout-raise":
    cands = [r for r in holders(src) if r.get("status") in ("inProgress", "halted")]
    if not cands:
        fail(f"versionCode {vc} has no in-progress or halted production rollout. Nothing to raise.")
    current = float(cands[0].get("userFraction") or 0)
    new = float(fraction)
    if new < current:
        fail(f"New fraction {new} is below the current rollout fraction {current}. Rollouts only go up.")
    print(f"precheck ok: raise versionCode {vc} from {current} to {new}")
    sys.exit(0)

if action == "rollout-complete":
    if not [r for r in holders(src) if r.get("status") in ("inProgress", "halted")]:
        fail(f"versionCode {vc} has no in-progress or halted production rollout to complete.")
    print(f"precheck ok: complete versionCode {vc}")
    sys.exit(0)

if action == "rollout-halt":
    if not [r for r in holders(src) if r.get("status") == "inProgress"]:
        fail(f"versionCode {vc} has no in-progress production rollout to halt.")
    print(f"precheck ok: halt versionCode {vc}")
    sys.exit(0)

fail(f"unknown action {action}")
PY
}

# play_call <method> <url> <out_file> [json_body]
# Prints the HTTP status code. curl failure (no connection) is an error.
play_call() {
  local method="$1" url="$2" out="$3" body="${4:-}" code
  local -a args=(-sS -o "$out" -w '%{http_code}' -X "$method" -H "Authorization: Bearer $PLAY_ACCESS_TOKEN")
  if [ -n "$body" ]; then
    args+=(-H 'Content-Type: application/json' --data "$body")
  fi
  code=$(curl "${args[@]}" "$url") || fail "Could not reach the Play API ($method)."
  printf '%s' "$code"
}

# json_field <file> <field>
json_field() {
  python3 - "$1" "$2" <<'PYF' || fail "Play's reply has no '$2' field."
import json, sys
try:
    print(json.load(open(sys.argv[1], encoding="utf-8"))[sys.argv[2]])
except Exception:
    sys.exit(1)
PYF
}

# fetch_track <track> <out_file>
# Reads one track inside the open edit. A track with no releases may return 404: treat it as empty.
fetch_track() {
  local track="$1" out="$2" code
  code=$(play_call GET "$API/edits/$EDIT_ID/tracks/$track" "$out")
  case "$code" in
    200) ;;
    404) printf '{"releases":[]}' > "$out" ;;
    *) fail "Play returned HTTP $code reading the $track track." ;;
  esac
}

main() {
  if [ "$#" -lt 2 ]; then
    fail "usage: $0 <action> <version_code> [user_fraction] [rollout]"
  fi
  if [ -z "${PLAY_ACCESS_TOKEN:-}" ]; then
    fail "PLAY_ACCESS_TOKEN is empty. The Google auth step must run first (Workload Identity Federation)."
  fi

  local plan action vc from_track fraction rollout=""
  plan=$(bash "$here/play_promote_plan.sh" "$@") || exit 1
  action="$1"; vc="$2"
  from_track=$(sed -n 's/^from_track=//p' <<<"$plan")
  fraction=$(sed -n 's/^user_fraction=//p' <<<"$plan")
  if [ "$action" = "promote-production" ]; then
    rollout="${4:-staged}"
  fi

  WORK=$(mktemp -d)
  umask 077
  trap cleanup EXIT

  local code
  code=$(play_call POST "$API/edits" "$WORK/edit.json" '{}')
  [ "$code" = "200" ] || fail "Play refused to open an edit for the pre-check (HTTP $code)."
  EDIT_ID=$(json_field "$WORK/edit.json" id)

  fetch_track "$from_track" "$WORK/from.json"
  local prod_arg=""
  if [ "$action" = "promote-production" ]; then
    fetch_track production "$WORK/prod.json"
    prod_arg="$WORK/prod.json"
  fi
  check_promotion "$action" "$vc" "$fraction" "$WORK/from.json" "$prod_arg" "$rollout"
}

if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  main "$@"
fi

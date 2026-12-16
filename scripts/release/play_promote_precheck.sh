#!/usr/bin/env bash
# Read-only pre-check for a Play promotion. Runs before Gradle in play-promote.yml.
#
# gradle-play-publisher 4.1.1 does not check --version-code: it overwrites the versionCodes on the
# source track's releases and Play accepts any uploaded code. This script reads the Play state and
# refuses a request that would move the wrong build. It makes no edit and sends no change:
# it opens an edit only to read the track, then deletes that edit.
#
# Usage: play_promote_precheck.sh <action> <version_code> [user_fraction] [rollout] <service_account_json>
#   Needs curl, openssl and python3. The package defaults to ai.jandal.assistant (PLAY_PACKAGE overrides).
#
# Sourced by play_promote_precheck_test (test_play_promote_plan.sh) for the pure functions, which need
# no credentials: make_jwt, check_promotion.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PLAY_PACKAGE="${PLAY_PACKAGE:-ai.jandal.assistant}"
API="https://androidpublisher.googleapis.com/androidpublisher/v3/applications/$PLAY_PACKAGE"
TOKEN_URL="https://oauth2.googleapis.com/token"
SCOPE="https://www.googleapis.com/auth/androidpublisher"

fail() {
  echo "::error::$*" >&2
  exit 1
}

b64url() {
  openssl base64 -A | tr '+/' '-_' | tr -d '='
}

# make_jwt <client_email> <private_key_pem_file> <now_epoch>
# Prints a signed RS256 JWT for the Play API scope. Pure: no network.
make_jwt() {
  local email="$1" key="$2" now="$3"
  local header claims signing sig
  header=$(printf '{"alg":"RS256","typ":"JWT"}' | b64url)
  claims=$(python3 -c 'import json,sys; print(json.dumps({"iss":sys.argv[1],"scope":sys.argv[2],"aud":sys.argv[3],"iat":int(sys.argv[4]),"exp":int(sys.argv[4])+3600}, separators=(",",":")))' \
    "$email" "$SCOPE" "$TOKEN_URL" "$now" | b64url)
  signing="$header.$claims"
  sig=$(printf '%s' "$signing" | openssl dgst -sha256 -sign "$key" -binary | b64url)
  printf '%s.%s' "$signing" "$sig"
}

# check_promotion <action> <version_code> <user_fraction> <from_track_json> [production_track_json]
# Pure JSON check. Returns 0 if the request matches Play's state, 1 with an ::error:: line otherwise.
# Track JSON is the Play tracks.get response: {"releases":[{"status","versionCodes":["12"],"userFraction"}]}.
check_promotion() {
  local action="$1" vc="$2" fraction="$3" from_json="$4" prod_json="${5:-}"
  python3 - "$action" "$vc" "$fraction" "$from_json" "$prod_json" <<'PY'
import json, sys

action, vc, fraction, from_path, prod_path = sys.argv[1:6]
vc = int(vc)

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

if action in ("promote-beta", "promote-production"):
    top = highest(src)
    if top != vc:
        fail(f"versionCode {vc} is not the highest on the source track (highest is {top}). Refusing to promote.")
    if action == "promote-production":
        running = [r for r in releases(prod) if r.get("status") == "inProgress"]
        if running:
            fail("A production rollout is already in progress. Finish it (rollout-complete) or halt it before starting another.")
    print(f"precheck ok: {action} of versionCode {vc} matches the source track")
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

# fetch_track <token> <edit_id> <track> <out_file>
# Reads one track inside an open edit. A track that does not exist yet is an empty track.
fetch_track() {
  local token="$1" edit="$2" track="$3" out="$4" code
  code=$(curl -sS -o "$out" -w '%{http_code}' \
    -H "Authorization: Bearer $token" \
    "$API/edits/$edit/tracks/$track") || fail "Could not read the $track track from Play."
  if [ "$code" = "404" ]; then
    printf '{"releases":[]}' > "$out"
  elif [ "$code" != "200" ]; then
    fail "Play returned HTTP $code reading the $track track."
  fi
}

main() {
  if [ "$#" -lt 3 ]; then
    fail "usage: $0 <action> <version_code> [user_fraction] [rollout] <service_account_json>"
  fi
  local sa_json="${*: -1}"
  local args=("${@:1:$#-1}")
  local plan
  plan=$(bash "$here/play_promote_plan.sh" "${args[@]}") || exit 1
  local action="${args[0]}" vc="${args[1]}" fraction="" from_track promote_track
  from_track=$(sed -n 's/^from_track=//p' <<<"$plan")
  promote_track=$(sed -n 's/^promote_track=//p' <<<"$plan")
  fraction=$(sed -n 's/^user_fraction=//p' <<<"$plan")

  local work email key token edit_json edit
  work=$(mktemp -d)
  trap 'rm -rf "$work"' EXIT
  umask 077

  email=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["client_email"])' "$sa_json")
  python3 -c 'import json,sys; sys.stdout.write(json.load(open(sys.argv[1]))["private_key"])' "$sa_json" > "$work/key.pem"
  local jwt
  jwt=$(make_jwt "$email" "$work/key.pem" "$(date +%s)")
  token=$(curl -sS -X POST "$TOKEN_URL" \
    --data-urlencode "grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer" \
    --data-urlencode "assertion=$jwt" \
    | python3 -c 'import json,sys; print(json.load(sys.stdin)["access_token"])') \
    || fail "Could not get a Play access token from the service account."

  # Open an edit (read only; it is deleted below and nothing is committed).
  edit_json=$(curl -sS -X POST -H "Authorization: Bearer $token" -H 'Content-Type: application/json' \
    -d '{}' "$API/edits") || fail "Could not open a Play edit for the pre-check."
  edit=$(python3 -c 'import json,sys; print(json.loads(sys.argv[1])["id"])' "$edit_json")
  # shellcheck disable=SC2064
  trap "curl -sS -o /dev/null -X DELETE -H 'Authorization: Bearer $token' '$API/edits/$edit' || true; rm -rf '$work'" EXIT

  fetch_track "$token" "$edit" "$from_track" "$work/from.json"
  local prod_arg=""
  if [ "$action" = "promote-production" ]; then
    fetch_track "$token" "$edit" production "$work/prod.json"
    prod_arg="$work/prod.json"
  fi
  check_promotion "$action" "$vc" "$fraction" "$work/from.json" "$prod_arg"
}

if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  main "$@"
fi

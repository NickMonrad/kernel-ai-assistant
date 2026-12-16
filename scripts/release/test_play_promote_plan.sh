#!/usr/bin/env bash
# Tests the step-order and versionCode guards in play_promote_plan.sh. No credentials, no network.
set -uo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
plan="$here/play_promote_plan.sh"
failures=0

# expect_ok <label> <expected-substring> <args...>
expect_ok() {
  local label="$1" expected="$2"; shift 2
  local out
  if ! out="$("$plan" "$@" 2>&1)"; then
    echo "FAIL (refused, expected accept): $label -> $out"; failures=$((failures + 1)); return
  fi
  if ! grep -qx -- "$expected" <<<"$out"; then
    echo "FAIL (missing '$expected'): $label -> $out"; failures=$((failures + 1)); return
  fi
  echo "ok: $label"
}

# expect_refused <label> <args...>
expect_refused() {
  local label="$1"; shift
  local out
  if out="$("$plan" "$@" 2>&1)"; then
    echo "FAIL (accepted, expected refusal): $label -> $out"; failures=$((failures + 1)); return
  fi
  if ! grep -q '::error::' <<<"$out"; then
    echo "FAIL (no ::error:: message): $label -> $out"; failures=$((failures + 1)); return
  fi
  echo "ok: refused $label"
}

expect_ok "promote-beta maps internal to beta" "promote_track=beta" promote-beta 42
expect_ok "promote-beta is full release" "release_status=completed" promote-beta 42
expect_ok "promote-production starts at fraction" "release_status=inProgress" promote-production 42 0.1
expect_ok "promote-production from beta" "from_track=beta" promote-production 42 0.1
expect_ok "rollout-raise keeps production" "promote_track=production" rollout-raise 42 0.5
expect_ok "rollout-complete is completed" "release_status=completed" rollout-complete 42
expect_ok "rollout-halt is halted" "release_status=halted" rollout-halt 42
expect_ok "production steps use play-production" "environment=play-production" rollout-halt 42
expect_ok "beta step uses play-release" "environment=play-release" promote-beta 42

# Step-order guard: skips and the retired alpha track are refused.
expect_refused "internal to production (skip beta)" promote-production-from-internal 42 0.1
expect_refused "internal to alpha (retired path)" promote-alpha 42
expect_refused "unknown action" upload 42
expect_refused "beta to beta" promote-beta-again 42
expect_refused "promote-beta with a fraction" promote-beta 42 0.1
expect_refused "rollout-complete with a fraction" rollout-complete 42 0.5
expect_refused "rollout-halt with a fraction" rollout-halt 42 0.5

# Fraction guard: start/raise need 0 < f < 1.
expect_ok "promote-production defaults to staged 0.1" "user_fraction=0.1" promote-production 42
expect_ok "promote-production staged is inProgress" "release_status=inProgress" promote-production 42 "" staged
expect_ok "promote-production full goes to 100%" "release_status=completed" promote-production 42 "" full
expect_ok "promote-production full is production track" "promote_track=production" promote-production 42 "" full
expect_refused "promote-production full with a fraction" promote-production 42 0.1 full
expect_refused "promote-production unknown rollout" promote-production 42 0.1 half
expect_refused "rollout given to promote-beta" promote-beta 42 "" full
expect_refused "promote-production fraction 0" promote-production 42 0
expect_refused "promote-production fraction 1" promote-production 42 1
expect_refused "rollout-raise fraction above 1" rollout-raise 42 1.5
expect_refused "fraction without leading 0" rollout-raise 42 .5
expect_refused "fraction not a number" rollout-raise 42 abc

# versionCode guard.
expect_refused "versionCode missing" promote-beta
expect_refused "versionCode zero" promote-beta 0
expect_refused "versionCode with letters" promote-beta 12a
expect_refused "versionCode with leading zero" promote-beta 012
expect_refused "versionCode above Play limit" promote-beta 2100000001
expect_refused "too many arguments" promote-beta 42 0.1 extra

# ── Read-only pre-check (play_promote_precheck.sh): fixture JSON, no network ──
precheck="$here/play_promote_precheck.sh"
fx="$(mktemp -d)"
trap 'rm -rf "$fx"' EXIT

cat > "$fx/internal.json" <<'JSON'
{"releases":[{"status":"completed","versionCodes":["41"]},{"status":"completed","versionCodes":["42"]}]}
JSON
cat > "$fx/internal_mixed.json" <<'JSON'
{"releases":[{"status":"completed","versionCodes":["43","44"]}]}
JSON
cat > "$fx/beta.json" <<'JSON'
{"releases":[{"status":"completed","versionCodes":["40"]}]}
JSON
cat > "$fx/beta_two.json" <<'JSON'
{"releases":[{"status":"completed","versionCodes":["40","41"]}]}
JSON
cat > "$fx/prod_empty.json" <<'JSON'
{"releases":[]}
JSON
cat > "$fx/prod_running.json" <<'JSON'
{"releases":[{"status":"inProgress","versionCodes":["39"],"userFraction":0.1}]}
JSON
cat > "$fx/prod_rollout.json" <<'JSON'
{"releases":[{"status":"inProgress","versionCodes":["40"],"userFraction":0.1}]}
JSON
cat > "$fx/prod_halted.json" <<'JSON'
{"releases":[{"status":"halted","versionCodes":["40"],"userFraction":0.5}]}
JSON
cat > "$fx/prod_completed.json" <<'JSON'
{"releases":[{"status":"completed","versionCodes":["40"]}]}
JSON

# expect_check <ok|refused> <label> <action> <vc> <fraction> <from_json> [prod_json]
expect_check() {
  local want="$1" label="$2"; shift 2
  local out rc
  out="$( (source "$precheck"; check_promotion "$@") 2>&1 )" && rc=0 || rc=$?
  if [ "$want" = ok ] && [ "$rc" -ne 0 ]; then
    echo "FAIL (refused, expected ok): $label -> $out"; failures=$((failures + 1)); return
  fi
  if [ "$want" = refused ]; then
    if [ "$rc" -eq 0 ]; then echo "FAIL (accepted, expected refusal): $label -> $out"; failures=$((failures + 1)); return; fi
    if ! grep -q '::error::' <<<"$out"; then echo "FAIL (no ::error::): $label -> $out"; failures=$((failures + 1)); return; fi
  fi
  echo "ok: precheck $want $label"
}

expect_check ok "promote-beta when the source track's highest code matches" promote-beta 42 "" "$fx/internal.json"
expect_check refused "promote-beta when the code is not the highest on internal" promote-beta 41 "" "$fx/internal.json"
expect_check refused "promote-beta when the code is absent from internal" promote-beta 99 "" "$fx/internal.json"
expect_check ok "promote-beta with two codes in one release (highest is the top code)" promote-beta 44 "" "$fx/internal_mixed.json"
expect_check ok "promote-production from beta, nothing running" promote-production 40 0.1 "$fx/beta.json" "$fx/prod_empty.json"
expect_check refused "promote-production while a production rollout is inProgress" promote-production 40 0.1 "$fx/beta.json" "$fx/prod_running.json"
expect_check refused "promote-production when the code is not the highest on beta" promote-production 40 0.1 "$fx/beta_two.json" "$fx/prod_empty.json"
expect_check ok "rollout-raise 0.1 to 0.5 on the inProgress release" rollout-raise 40 0.5 "$fx/prod_rollout.json"
expect_check ok "rollout-raise to the same fraction" rollout-raise 40 0.1 "$fx/prod_rollout.json"
expect_check refused "rollout-raise lowering the fraction" rollout-raise 40 0.05 "$fx/prod_rollout.json"
expect_check refused "rollout-raise for a code not on production" rollout-raise 41 0.5 "$fx/prod_rollout.json"
expect_check ok "rollout-raise resumes a halted release at or above its fraction" rollout-raise 40 0.5 "$fx/prod_halted.json"
expect_check ok "rollout-complete on an inProgress release" rollout-complete 40 "" "$fx/prod_rollout.json"
expect_check ok "rollout-complete resumes a halted release" rollout-complete 40 "" "$fx/prod_halted.json"
expect_check refused "rollout-complete on an already completed release" rollout-complete 40 "" "$fx/prod_completed.json"
expect_check ok "rollout-halt on an inProgress release" rollout-halt 40 "" "$fx/prod_rollout.json"
expect_check refused "rollout-halt on a halted release" rollout-halt 40 "" "$fx/prod_halted.json"
expect_check refused "rollout-halt on a completed release" rollout-halt 40 "" "$fx/prod_completed.json"

# JWT: three parts, correct claims, signature verifies against the public key. Throwaway key, no network.
key="$fx/key.pem"; pub="$fx/pub.pem"
openssl genrsa -out "$key" 2048 2>/dev/null
openssl rsa -in "$key" -pubout -out "$pub" 2>/dev/null
jwt_out="$( (source "$precheck"; make_jwt "svc@example.iam.gserviceaccount.com" "$key" 1700000000) )"
if [ "$(awk -F. '{print NF}' <<<"$jwt_out")" -ne 3 ]; then
  echo "FAIL: JWT does not have three parts"; failures=$((failures + 1))
else
  python3 - "$jwt_out" "$fx" <<'PYJWT' || failures=$((failures + 1))
import base64, json, sys
jwt, fx = sys.argv[1], sys.argv[2]
def unb64(part):
    return base64.urlsafe_b64decode(part + "=" * (-len(part) % 4))
h, c, sig = jwt.split(".")
header = json.loads(unb64(h)); claims = json.loads(unb64(c))
assert header == {"alg": "RS256", "typ": "JWT"}, header
assert claims["iss"] == "svc@example.iam.gserviceaccount.com", claims
assert claims["scope"] == "https://www.googleapis.com/auth/androidpublisher", claims
assert claims["aud"] == "https://oauth2.googleapis.com/token", claims
assert claims["exp"] - claims["iat"] == 3600, claims
open(fx + "/sig.bin", "wb").write(unb64(sig))
open(fx + "/signing.txt", "w").write(h + "." + c)
PYJWT
  if [ -f "$fx/sig.bin" ] && openssl dgst -sha256 -verify "$pub" -signature "$fx/sig.bin" "$fx/signing.txt" >/dev/null 2>&1; then
    echo "ok: JWT claims and RS256 signature verify"
  else
    echo "FAIL: JWT signature does not verify"; failures=$((failures + 1))
  fi
fi

if [ "$failures" -ne 0 ]; then
  echo "$failures check(s) failed"
  exit 1
fi
echo "All play_promote_plan.sh guard checks passed."

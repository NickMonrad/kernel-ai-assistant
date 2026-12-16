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

if [ "$failures" -ne 0 ]; then
  echo "$failures check(s) failed"
  exit 1
fi
echo "All play_promote_plan.sh guard checks passed."

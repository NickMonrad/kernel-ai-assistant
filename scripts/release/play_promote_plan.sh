#!/usr/bin/env bash
# Validates one Play promotion request and prints its plan. Touches nothing and needs no credentials.
#
# Usage: play_promote_plan.sh <action> <version_code> [user_fraction] [rollout]
#
# Actions (the only legal steps on the release path internal -> beta -> production):
#   promote-beta        internal -> beta, full release            (environment play-release)
#   promote-production  beta -> production                         (environment play-production)
#                         rollout=staged (default): staged rollout, user_fraction defaults to 0.1
#                         rollout=full: first production release straight to 100%
#   rollout-raise       production: raise an in-progress rollout   (environment play-production)
#   rollout-complete    production: roll out to 100%              (environment play-production)
#   rollout-halt        production: halt the rollout              (environment play-production)
#
# On success prints KEY=VALUE lines (from_track, promote_track, release_status, user_fraction,
# environment, version_code) and exits 0. On refusal prints an ::error:: line to stderr and exits 1.
set -euo pipefail

usage() {
  echo "::error::usage: $0 <promote-beta|promote-production|rollout-raise|rollout-complete|rollout-halt> <version_code> [user_fraction] [rollout]" >&2
}

fail() {
  echo "::error::$*" >&2
  exit 1
}

if [ "$#" -lt 2 ] || [ "$#" -gt 4 ]; then
  usage
  exit 1
fi

action="$1"
version_code="$2"
user_fraction="${3:-}"
rollout="${4:-}"

# Same bounds as the play-release workflow's bundle_only check (Play versionCode is a 32-bit int).
if ! [[ "$version_code" =~ ^[1-9][0-9]{0,9}$ ]] || [ "$version_code" -gt 2100000000 ]; then
  fail "version_code must be an integer between 1 and 2100000000 (got '$version_code')"
fi

check_fraction() {
  if ! [[ "$user_fraction" =~ ^0\.[0-9]+$ ]] \
    || ! awk -v f="$user_fraction" 'BEGIN { exit !(f > 0 && f < 1) }'; then
    fail "$action needs user_fraction greater than 0 and less than 1, such as 0.1 (got '$user_fraction')"
  fi
}

forbid_fraction() {
  if [ -n "$user_fraction" ]; then
    fail "$action does not take user_fraction (got '$user_fraction')"
  fi
}

forbid_rollout() {
  if [ -n "$rollout" ]; then
    fail "$action does not take rollout (got '$rollout')"
  fi
}

case "$action" in
  promote-beta)
    forbid_fraction; forbid_rollout
    from_track=internal; promote_track=beta; release_status=completed
    environment=play-release
    ;;
  promote-production)
    case "$rollout" in
      ""|staged)
        # Owner decision: an update to production starts as a staged rollout at 0.1.
        if [ -z "$user_fraction" ]; then user_fraction=0.1; fi
        check_fraction
        release_status=inProgress
        ;;
      full)
        # Owner decision: the very first production release can go straight to 100%.
        forbid_fraction
        release_status=completed
        ;;
      *) fail "rollout must be 'staged' or 'full' (got '$rollout')" ;;
    esac
    from_track=beta; promote_track=production
    environment=play-production
    ;;
  rollout-raise)
    forbid_rollout
    check_fraction
    from_track=production; promote_track=production; release_status=inProgress
    environment=play-production
    ;;
  rollout-complete)
    forbid_fraction; forbid_rollout
    from_track=production; promote_track=production; release_status=completed
    environment=play-production
    ;;
  rollout-halt)
    forbid_fraction; forbid_rollout
    from_track=production; promote_track=production; release_status=halted
    environment=play-production
    ;;
  *)
    # Anything else, including skips such as internal -> production or alpha, is refused.
    fail "unknown or disallowed action '$action'. Allowed: promote-beta, promote-production, rollout-raise, rollout-complete, rollout-halt. The path is internal -> beta -> production; no other step is allowed."
    ;;
esac

echo "from_track=$from_track"
echo "promote_track=$promote_track"
echo "release_status=$release_status"
echo "user_fraction=$user_fraction"
echo "environment=$environment"
echo "version_code=$version_code"

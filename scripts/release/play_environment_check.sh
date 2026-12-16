#!/usr/bin/env bash
# Checks that a deployment environment exists and is protected, before the approval gate.
#
# Why: when a job names an environment that does not exist, GitHub creates it silently with no
# protection rules, so the reviewer gate would not hold. With keyless sign-in there is no secret whose
# absence would stop the job, so this check is what refuses an unprotected environment.
#
# Usage: play_environment_check.sh <environment>
#   Needs GH_TOKEN and GITHUB_REPOSITORY (both set by GitHub Actions). Needs curl and python3.
#
# Refuses unless: HTTP 200; a required_reviewers rule has at least one reviewer; can_admins_bypass is
# false; and deployment_branch_policy is set.
#
# Sourced by test_play_promote_plan.sh for check_environment_json (pure, no network).
set -euo pipefail

WORK=""

fail() {
  echo "::error::$*" >&2
  exit 1
}

cleanup() {
  if [ -n "$WORK" ]; then
    rm -rf "$WORK"
  fi
}

# check_environment_json <environment_name> <environment_json_file>
# Pure check of the GitHub "get an environment" response. Returns 0 when protected, 1 with ::error::.
check_environment_json() {
  python3 - "$1" "$2" <<'PY'
import json, sys

name, path = sys.argv[1], sys.argv[2]
try:
    with open(path, encoding="utf-8") as f:
        env = json.load(f)
except (OSError, ValueError):
    print(f"::error::Environment '{name}' reply is not JSON. Refusing.", file=sys.stderr)
    sys.exit(1)

problems = []
reviewers = [
    reviewer
    for rule in (env.get("protection_rules") or [])
    if rule.get("type") == "required_reviewers"
    for reviewer in (rule.get("reviewers") or [])
]
if not reviewers:
    problems.append("no required reviewer")
if env.get("can_admins_bypass") is not False:
    problems.append("administrators can bypass the protection rules (turn that option off)")
if not env.get("deployment_branch_policy"):
    problems.append("no deployment branch policy (select main only)")

if problems:
    print(f"::error::Environment '{name}' is not protected: {'; '.join(problems)}. Refusing before approval.", file=sys.stderr)
    sys.exit(1)
print(f"environment check ok: '{name}' has a required reviewer, admin bypass off, and a branch policy")
PY
}

main() {
  if [ "$#" -ne 1 ]; then
    fail "usage: $0 <environment>"
  fi
  local name="$1" code
  if [ -z "${GH_TOKEN:-}" ] || [ -z "${GITHUB_REPOSITORY:-}" ]; then
    fail "GH_TOKEN and GITHUB_REPOSITORY must be set to check environment '$name'."
  fi
  WORK=$(mktemp -d)
  trap cleanup EXIT
  umask 077
  code=$(curl -sS -o "$WORK/env.json" -w '%{http_code}' \
    -H "Authorization: Bearer $GH_TOKEN" \
    -H 'Accept: application/vnd.github+json' \
    -H 'X-GitHub-Api-Version: 2022-11-28' \
    "https://api.github.com/repos/$GITHUB_REPOSITORY/environments/$name") \
    || fail "Could not reach the GitHub API to read environment '$name'."
  if [ "$code" != "200" ]; then
    fail "Environment '$name' could not be read (HTTP $code). If it does not exist, create it with a required reviewer, admin bypass off and main-only branch policy before the first non-dry run (docs/PLAY_RELEASE_BUILD.md). A 403 means the token cannot read environments."
  fi
  check_environment_json "$name" "$WORK/env.json"
}

if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  main "$@"
fi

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
# Refuses unless: HTTP 200; a required_reviewers rule has at least one reviewer (play-production and
# play-release only; play-internal has a wait timer, no reviewer); can_admins_bypass is false;
# deployment_branch_policy uses custom branch policies; and the environment's deployment branch policies
# name exactly the branches expected for it (read from the deployment-branch-policies endpoint, which must
# also return HTTP 200 and list every policy: total_count must match the list):
#   play-production, play-release: exactly `main`
#   play-internal:                 exactly `dev` and `main` (candidates from dev, hotfixes from main)
# Any other environment name is refused.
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

# check_environment_json <environment_name> <environment_json_file> [yes|no: require a reviewer, default yes]
# Pure check of the GitHub "get an environment" response. Returns 0 when protected, 1 with ::error::.
check_environment_json() {
  python3 - "$1" "$2" "${3:-yes}" <<'PY'
import json, sys

name, path, need_reviewer = sys.argv[1], sys.argv[2], sys.argv[3]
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
if need_reviewer == "yes" and not reviewers:
    problems.append("no required reviewer")
if env.get("can_admins_bypass") is not False:
    problems.append("administrators can bypass the protection rules (turn that option off)")
dbp = env.get("deployment_branch_policy")
if not isinstance(dbp, dict) or dbp.get("custom_branch_policies") is not True:
    problems.append("no custom deployment branch policy (select 'Selected branches', main only)")

if problems:
    print(f"::error::Environment '{name}' is not protected: {'; '.join(problems)}. Refusing before approval.", file=sys.stderr)
    sys.exit(1)
print(f"environment check ok: '{name}' has {'a required reviewer, ' if need_reviewer == 'yes' else ''}admin bypass off, and a branch policy")
PY
}

# check_branch_policies_json <environment_name> <deployment_branch_policies_json_file> [expected branches, space-separated, default "main"]
# Pure check of the GitHub "list deployment branch policies" response. Passes only when the list holds
# exactly the expected branch policies (type branch, no globs), and total_count agrees with the list
# (so no page was missed). Returns 0 when it matches, 1 with ::error:: otherwise.
check_branch_policies_json() {
  python3 - "$1" "$2" "${3:-main}" <<'PY'
import json, sys

name, path, expected_arg = sys.argv[1], sys.argv[2], sys.argv[3]
expected = sorted((b, "branch") for b in expected_arg.split())
try:
    with open(path, encoding="utf-8") as f:
        data = json.load(f)
except (OSError, ValueError):
    print(f"::error::Environment '{name}' branch policy reply is not JSON. Refusing.", file=sys.stderr)
    sys.exit(1)

policies = data.get("branch_policies") if isinstance(data, dict) else None
if not isinstance(policies, list):
    print(f"::error::Environment '{name}' branch policy reply has no list. Refusing.", file=sys.stderr)
    sys.exit(1)

shape = [(p.get("name"), p.get("type")) for p in policies if isinstance(p, dict)]
if len(shape) != len(policies) or data.get("total_count") != len(policies):
    print(f"::error::Environment '{name}' branch policy list is incomplete. Refusing.", file=sys.stderr)
    sys.exit(1)
if sorted(shape) != expected:
    listed = ", ".join(f"{n} ({t})" for n, t in shape) or "none"
    want = " and ".join(b for b, _ in expected)
    print(f"::error::Environment '{name}' must deploy from {want} only; it lists: {listed}. Refusing before approval.", file=sys.stderr)
    sys.exit(1)
print(f"branch policy check ok: '{name}' deploys from {' and '.join(b for b, _ in expected)} only")
PY
}

main() {
  if [ "$#" -ne 1 ]; then
    fail "usage: $0 <environment>"
  fi
  local name="$1" code reviewer branches
  case "$name" in
    play-production|play-release) reviewer=yes; branches=main ;;
    play-internal) reviewer=no; branches="dev main" ;;
    *) fail "No branch expectation for environment '$name'. Refusing (only play-production, play-release and play-internal are checked)." ;;
  esac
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
  check_environment_json "$name" "$WORK/env.json" "$reviewer" || exit 1
  # Fail closed: the policy list must be readable and must name exactly the expected branches.
  code=$(curl -sS -o "$WORK/policies.json" -w '%{http_code}' \
    -H "Authorization: Bearer $GH_TOKEN" \
    -H 'Accept: application/vnd.github+json' \
    -H 'X-GitHub-Api-Version: 2022-11-28' \
    "https://api.github.com/repos/$GITHUB_REPOSITORY/environments/$name/deployment-branch-policies") \
    || fail "Could not reach the GitHub API to read branch policies of environment '$name'."
  if [ "$code" != "200" ]; then
    fail "Branch policies of environment '$name' could not be read (HTTP $code). Refusing: the check must see exactly: $branches."
  fi
  check_branch_policies_json "$name" "$WORK/policies.json" "$branches"
}

if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  main "$@"
fi

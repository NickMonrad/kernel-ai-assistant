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

expect_ok "internal to production is allowed" "from_track=internal" promote-production 42 0.1
expect_ok "internal to production targets production" "promote_track=production" promote-production 42 0.1
expect_refused "internal to beta is refused (promote-beta retired)" promote-beta 42
expect_ok "promote-production starts at fraction" "release_status=inProgress" promote-production 42 0.1
expect_ok "rollout-raise keeps production" "promote_track=production" rollout-raise 42 0.5
expect_ok "rollout-complete is completed" "release_status=completed" rollout-complete 42
expect_ok "rollout-halt is halted" "release_status=halted" rollout-halt 42
expect_ok "production steps use play-production" "environment=play-production" rollout-halt 42
expect_ok "production promotion uses play-production" "environment=play-production" promote-production 42 0.1

# Step-order guard: skips and the retired alpha track are refused.
expect_refused "unknown action name" promote-production-from-beta 42 0.1
expect_refused "internal to alpha (retired path)" promote-alpha 42
expect_refused "unknown action" upload 42
expect_refused "beta to beta (no such action)" promote-beta-again 42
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
expect_refused "rollout given to retired promote-beta" promote-beta 42 "" full
expect_refused "promote-production fraction 0" promote-production 42 0
expect_refused "promote-production fraction 1" promote-production 42 1
expect_refused "rollout-raise fraction above 1" rollout-raise 42 1.5
expect_refused "fraction without leading 0" rollout-raise 42 .5
expect_refused "fraction not a number" rollout-raise 42 abc

# versionCode guard.
expect_refused "versionCode missing" promote-production
expect_refused "versionCode zero" promote-production 0
expect_refused "versionCode with letters" promote-production 12a
expect_refused "versionCode with leading zero" promote-production 012
expect_refused "versionCode above Play limit" promote-production 2100000001
expect_refused "too many arguments" promote-production 42 0.1 extra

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

expect_check ok "promote-production when the source track's highest code matches" promote-production 42 0.1 "$fx/internal.json" "$fx/prod_empty.json"
expect_check refused "promote-production when the code is not the highest on internal" promote-production 41 0.1 "$fx/internal.json" "$fx/prod_empty.json"
expect_check refused "promote-production when the code is absent from internal" promote-production 99 0.1 "$fx/internal.json" "$fx/prod_empty.json"
expect_check ok "promote-production with two codes in one release (highest is the top code)" promote-production 44 0.1 "$fx/internal_mixed.json" "$fx/prod_empty.json"
expect_check refused "promote-production with a code only on beta (not on internal)" promote-production 40 0.1 "$fx/internal.json" "$fx/prod_empty.json"
expect_check refused "promote-production while a production rollout is inProgress" promote-production 42 0.1 "$fx/internal.json" "$fx/prod_running.json"
expect_check refused "retired promote-beta from internal" promote-beta 42 "" "$fx/internal.json"
expect_check ok "rollout-raise 0.1 to 0.5 on the inProgress release" rollout-raise 40 0.5 "$fx/prod_rollout.json"
expect_check ok "rollout-raise to the same fraction" rollout-raise 40 0.1 "$fx/prod_rollout.json"
expect_check refused "rollout-raise lowering the fraction" rollout-raise 40 0.05 "$fx/prod_rollout.json"
expect_check refused "rollout-raise for a code not on production" rollout-raise 41 0.5 "$fx/prod_rollout.json"
expect_check ok "rollout-raise resumes a halted release at or above its fraction" rollout-raise 40 0.5 "$fx/prod_halted.json"
expect_check ok "rollout-complete on an inProgress release" rollout-complete 40 "" "$fx/prod_rollout.json"
expect_check ok "rollout-complete resumes a halted release" rollout-complete 40 "" "$fx/prod_halted.json"
expect_check refused "full rollout when production already has a release" promote-production 42 "" "$fx/internal.json" "$fx/prod_completed.json" full
expect_check refused "full rollout when production has a running rollout" promote-production 42 "" "$fx/internal.json" "$fx/prod_running.json" full
expect_check ok "full rollout allowed on an empty production track (first release)" promote-production 42 "" "$fx/internal.json" "$fx/prod_empty.json" full
expect_check refused "full rollout when the code is not the highest on internal" promote-production 41 "" "$fx/internal.json" "$fx/prod_empty.json" full
expect_check refused "rollout-complete on an already completed release" rollout-complete 40 "" "$fx/prod_completed.json"
expect_check ok "rollout-halt on an inProgress release" rollout-halt 40 "" "$fx/prod_rollout.json"
expect_check refused "rollout-halt on a halted release" rollout-halt 40 "" "$fx/prod_halted.json"
expect_check refused "rollout-halt on a completed release" rollout-halt 40 "" "$fx/prod_completed.json"

cat > "$fx/prod_same.json" <<'JSON'
{"releases":[{"status":"completed","versionCodes":["42"]}]}
JSON

expect_check refused "promote-production when production already has the same code" promote-production 42 0.1 "$fx/internal.json" "$fx/prod_same.json"
expect_check ok "promote-production when production has only a lower code" promote-production 42 0.1 "$fx/internal.json" "$fx/prod_completed.json"
expect_check ok "rollout-raise of the production code is not blocked by the same-code guard" rollout-raise 40 0.5 "$fx/prod_rollout.json"

# ── Pre-check main(): HTTP flow against a stub curl (no network) ──
stub="$fx/bin"; mkdir -p "$stub"
cat > "$stub/curl" <<'STUB'
#!/usr/bin/env bash
# Stub Play API: answers the edit, track and delete calls the pre-check makes.
out=/dev/null; method=GET; url=""
while [ $# -gt 0 ]; do
  case "$1" in
    -o) out="$2"; shift 2 ;;
    -X) method="$2"; shift 2 ;;
    -w|-H|--data|-d) shift 2 ;;
    -sS|-s) shift ;;
    http*) url="$1"; shift ;;
    *) shift ;;
  esac
done
echo "$method $url" >> "$FAKE_LOG"
if [ "${FAKE_HTTP_FAIL:-}" = tracks ] && [[ "$url" == */tracks/* ]]; then printf 500; exit 0; fi
case "$method $url" in
  "POST "*/edits) printf '{"id":"E1"}' > "$out"; printf 200 ;;
  "GET "*/tracks/internal) cp "$FAKE_INTERNAL" "$out"; printf 200 ;;
  "GET "*/tracks/beta) cp "$FAKE_BETA" "$out"; printf 200 ;;
  "GET "*/tracks/production) cp "$FAKE_PROD" "$out"; printf 200 ;;
  "DELETE "*) printf 204 ;;
  *) printf 500 ;;
esac
STUB
chmod +x "$stub/curl"
precheck_main() { env PATH="$stub:$PATH" FAKE_LOG="$fx/calls.log" FAKE_INTERNAL="$fx/internal.json" \
  FAKE_BETA="$fx/beta.json" FAKE_PROD="$fx/prod_empty.json" "$@"; }

run_main() { # <label> <want ok|refused> <env...> -- <args...>
  local label="$1" want="$2"; shift 2
  local out rc
  : > "$fx/calls.log"
  out="$( (precheck_main "$@") 2>&1 )" && rc=0 || rc=$?
  if [ "$want" = ok ] && [ "$rc" -ne 0 ]; then echo "FAIL (refused): $label -> $out"; failures=$((failures + 1)); return; fi
  if [ "$want" = refused ] && [ "$rc" -eq 0 ]; then echo "FAIL (accepted): $label -> $out"; failures=$((failures + 1)); return; fi
  if [ "$want" = refused ] && ! grep -q '::error::' <<<"$out"; then echo "FAIL (no ::error::): $label -> $out"; failures=$((failures + 1)); return; fi
  # The edit must always be deleted once it was opened.
  if grep -q "POST .*/edits$" "$fx/calls.log" && ! grep -q "^DELETE " "$fx/calls.log"; then
    echo "FAIL (edit not deleted): $label"; failures=$((failures + 1)); return
  fi
  echo "ok: precheck main $want $label"
}

precheck_script="$precheck"
run_main "promote-production, highest on internal, opens and deletes the edit" ok \
  PLAY_ACCESS_TOKEN=t bash "$precheck_script" promote-production 42
run_main "promote-production, not highest, edit still deleted" refused \
  PLAY_ACCESS_TOKEN=t bash "$precheck_script" promote-production 41
run_main "no access token: refused before any call" refused \
  env -u PLAY_ACCESS_TOKEN bash "$precheck_script" promote-production 42
run_main "HTTP 500 reading a track: refused with ::error::" refused \
  FAKE_HTTP_FAIL=tracks PLAY_ACCESS_TOKEN=t bash "$precheck_script" promote-production 42

# ── Approval-environment check (play_environment_check.sh): fixture JSON and a stub API ──
envcheck="$here/play_environment_check.sh"
REVIEWED='"protection_rules":[{"type":"required_reviewers","reviewers":[{"type":"User","reviewer":{"login":"NickMonrad"}}]},{"type":"branch_policy"}]'
printf '{%s,"can_admins_bypass":false,"deployment_branch_policy":{"protected_branches":false,"custom_branch_policies":true}}' "$REVIEWED" > "$fx/env_ok.json"
printf '{%s,"can_admins_bypass":true,"deployment_branch_policy":{"protected_branches":false,"custom_branch_policies":true}}' "$REVIEWED" > "$fx/env_bypass.json"
printf '{"protection_rules":[{"type":"branch_policy"}],"can_admins_bypass":false,"deployment_branch_policy":{"protected_branches":false,"custom_branch_policies":true}}' > "$fx/env_no_reviewer.json"
printf '{"protection_rules":[{"type":"required_reviewers","reviewers":[]}],"can_admins_bypass":false,"deployment_branch_policy":{"protected_branches":false,"custom_branch_policies":true}}' > "$fx/env_empty_reviewers.json"
printf '{%s,"can_admins_bypass":false,"deployment_branch_policy":null}' "$REVIEWED" > "$fx/env_no_branch.json"
printf '{%s,"deployment_branch_policy":{"protected_branches":false,"custom_branch_policies":true}}' "$REVIEWED" > "$fx/env_bypass_missing.json"

printf '{%s,"can_admins_bypass":false,"deployment_branch_policy":{"protected_branches":true,"custom_branch_policies":false}}' "$REVIEWED" > "$fx/env_no_custom.json"
printf '{%s,"can_admins_bypass":false,"deployment_branch_policy":{"protected_branches":false}}' "$REVIEWED" > "$fx/env_custom_missing.json"
printf '{"total_count":1,"branch_policies":[{"id":1,"name":"main","type":"branch"}]}' > "$fx/pol_main.json"
printf '{"total_count":2,"branch_policies":[{"id":1,"name":"main","type":"branch"},{"id":2,"name":"dev","type":"branch"}]}' > "$fx/pol_main_dev.json"
printf '{"total_count":1,"branch_policies":[{"id":2,"name":"dev","type":"branch"}]}' > "$fx/pol_dev_only.json"
printf '{"total_count":0,"branch_policies":[]}' > "$fx/pol_empty.json"
printf '{"total_count":2,"branch_policies":[{"id":1,"name":"main","type":"branch"}]}' > "$fx/pol_short_page.json"
printf '{"total_count":1,"branch_policies":[{"id":1,"name":"main","type":"tag"}]}' > "$fx/pol_main_tag.json"
printf '{"total_count":1,"branch_policies":[{"id":1,"name":"main*","type":"branch"}]}' > "$fx/pol_glob.json"
printf 'not json' > "$fx/pol_garbled.json"
printf '{"total_count":3,"branch_policies":[{"id":1,"name":"main","type":"branch"},{"id":2,"name":"dev","type":"branch"},{"id":3,"name":"feature/x","type":"branch"}]}' > "$fx/pol_three.json"
# play-internal: no reviewer by design (wait timer only), admin bypass off, custom policies on
printf '{"protection_rules":[{"type":"wait_timer","wait_timer":5}],"can_admins_bypass":false,"deployment_branch_policy":{"protected_branches":false,"custom_branch_policies":true}}' > "$fx/env_internal_ok.json"
printf '{"protection_rules":[{"type":"wait_timer","wait_timer":5}],"can_admins_bypass":true,"deployment_branch_policy":{"protected_branches":false,"custom_branch_policies":true}}' > "$fx/env_internal_bypass.json"

# expect_env <ok|refused> <label> <env_json>
expect_env() {
  local want="$1" label="$2" json="$3" out rc
  out="$( (source "$envcheck"; check_environment_json play-production "$json") 2>&1 )" && rc=0 || rc=$?
  if [ "$want" = ok ] && [ "$rc" -ne 0 ]; then echo "FAIL (refused, expected ok): $label -> $out"; failures=$((failures + 1)); return; fi
  if [ "$want" = refused ]; then
    if [ "$rc" -eq 0 ]; then echo "FAIL (accepted, expected refusal): $label -> $out"; failures=$((failures + 1)); return; fi
    if ! grep -q '::error::' <<<"$out"; then echo "FAIL (no ::error::): $label -> $out"; failures=$((failures + 1)); return; fi
  fi
  echo "ok: environment $want $label"
}

expect_env ok "protected: reviewer, admin bypass off, branch policy set" "$fx/env_ok.json"
expect_env refused "admin bypass on" "$fx/env_bypass.json"
expect_env refused "admin bypass missing from the reply" "$fx/env_bypass_missing.json"
expect_env refused "no required reviewer" "$fx/env_no_reviewer.json"
expect_env refused "required reviewers list empty" "$fx/env_empty_reviewers.json"
expect_env refused "no deployment branch policy" "$fx/env_no_branch.json"
expect_env refused "branch policy set but custom policies off (all branches)" "$fx/env_no_custom.json"
expect_env refused "branch policy without the custom_branch_policies flag" "$fx/env_custom_missing.json"

# expect_policies <ok|refused> <label> <policies_json>
expect_policies() {
  local want="$1" label="$2" json="$3" out rc
  out="$( (source "$envcheck"; check_branch_policies_json play-production "$json") 2>&1 )" && rc=0 || rc=$?
  if [ "$want" = ok ] && [ "$rc" -ne 0 ]; then echo "FAIL (refused, expected ok): $label -> $out"; failures=$((failures + 1)); return; fi
  if [ "$want" = refused ]; then
    if [ "$rc" -eq 0 ]; then echo "FAIL (accepted, expected refusal): $label -> $out"; failures=$((failures + 1)); return; fi
    if ! grep -q '::error::' <<<"$out"; then echo "FAIL (no ::error::): $label -> $out"; failures=$((failures + 1)); return; fi
  fi
  echo "ok: branch policies $want $label"
}

expect_policies ok "only main, type branch, total matches" "$fx/pol_main.json"
expect_policies refused "main and dev" "$fx/pol_main_dev.json"
expect_policies refused "dev only (main missing)" "$fx/pol_dev_only.json"
expect_policies refused "no policies at all" "$fx/pol_empty.json"
expect_policies refused "total_count says 2 but one listed (page missed)" "$fx/pol_short_page.json"
expect_policies refused "main as a tag, not a branch" "$fx/pol_main_tag.json"
expect_policies refused "glob main*" "$fx/pol_glob.json"
expect_policies refused "reply not JSON" "$fx/pol_garbled.json"

# play-internal must deploy from exactly dev and main. play-production and play-release stay main only.
# expect_policies_for <ok|refused> <environment> <expected branches> <label> <policies_json>
expect_policies_for() {
  local want="$1" env_name="$2" branches="$3" label="$4" json="$5" out rc
  out="$( (source "$envcheck"; check_branch_policies_json "$env_name" "$json" "$branches") 2>&1 )" && rc=0 || rc=$?
  if [ "$want" = ok ] && [ "$rc" -ne 0 ]; then echo "FAIL (refused, expected ok): $env_name $label -> $out"; failures=$((failures + 1)); return; fi
  if [ "$want" = refused ]; then
    if [ "$rc" -eq 0 ]; then echo "FAIL (accepted, expected refusal): $env_name $label -> $out"; failures=$((failures + 1)); return; fi
    if ! grep -q '::error::' <<<"$out"; then echo "FAIL (no ::error::): $env_name $label -> $out"; failures=$((failures + 1)); return; fi
  fi
  echo "ok: $env_name branch policies $want $label"
}

expect_policies_for ok play-internal "dev main" "dev and main, type branch, total matches" "$fx/pol_main_dev.json"
expect_policies_for refused play-internal "dev main" "main only (dev missing)" "$fx/pol_main.json"
expect_policies_for refused play-internal "dev main" "dev only (main missing)" "$fx/pol_dev_only.json"
expect_policies_for refused play-internal "dev main" "dev, main and a feature branch" "$fx/pol_three.json"
expect_policies_for refused play-internal "dev main" "dev and main as a tag" "$fx/pol_main_tag.json"
expect_policies_for refused play-production "main" "dev and main (production must be main only)" "$fx/pol_main_dev.json"
expect_policies_for refused play-release "main" "dev and main (alpha must be main only)" "$fx/pol_main_dev.json"

# check_environment_json: play-internal passes without a reviewer only when it says so; the default still needs one.
expect_internal_env() {
  local want="$1" label="$2" json="$3" mode="$4" out rc
  out="$( (source "$envcheck"; check_environment_json play-internal "$json" "$mode") 2>&1 )" && rc=0 || rc=$?
  if [ "$want" = ok ] && [ "$rc" -ne 0 ]; then echo "FAIL (refused, expected ok): $label -> $out"; failures=$((failures + 1)); return; fi
  if [ "$want" = refused ] && [ "$rc" -eq 0 ]; then echo "FAIL (accepted, expected refusal): $label -> $out"; failures=$((failures + 1)); return; fi
  echo "ok: play-internal environment $want $label"
}
expect_internal_env ok "wait timer, no reviewer, bypass off (reviewer not required)" "$fx/env_internal_ok.json" no
expect_internal_env refused "wait timer, no reviewer, but the reviewer rule is required by default" "$fx/env_internal_ok.json" yes
expect_internal_env refused "admin bypass on (reviewer not required)" "$fx/env_internal_bypass.json" no

# main() with a stub API. The stub answers the environment read (FAKE_ENV_*) and the branch policy
# read (FAKE_POL_*), chosen by the URL. HTTP 404 on the environment and a bad policy list are refused.
estub="$fx/estub"; mkdir -p "$estub"
cat > "$estub/curl" <<'STUB'
#!/usr/bin/env bash
# Stub GitHub API: the deployment-branch-policies URL gets FAKE_POL_JSON / FAKE_POL_CODE, anything else
# gets FAKE_ENV_JSON / FAKE_ENV_CODE. The reply body is copied to the -o file.
out=/dev/null; url=""
while [ $# -gt 0 ]; do
  case "$1" in
    -o) out="$2"; shift 2 ;;
    -w|-H) shift 2 ;;
    -sS|-s) shift ;;
    http*) url="$1"; shift ;;
    *) shift ;;
  esac
done
if [[ "$url" == */deployment-branch-policies ]]; then
  cp "$FAKE_POL_JSON" "$out"; printf '%s' "$FAKE_POL_CODE"
else
  cp "$FAKE_ENV_JSON" "$out"; printf '%s' "$FAKE_ENV_CODE"
fi
STUB
chmod +x "$estub/curl"
env_main() { env PATH="$estub:$PATH" GH_TOKEN=t GITHUB_REPOSITORY=NickMonrad/kernel-ai-assistant \
  FAKE_ENV_JSON="$fx/env_ok.json" FAKE_POL_JSON="$fx/pol_main.json" FAKE_POL_CODE=200 "$@"; }

out="$( (env_main FAKE_ENV_CODE=200 bash "$envcheck" play-release) 2>&1 )" && rc=0 || rc=$?
if [ "$rc" -eq 0 ] && grep -q "environment check ok" <<<"$out" && grep -q "branch policy check ok" <<<"$out"; then echo "ok: environment main, HTTP 200 and protected, main only"; else echo "FAIL: environment main 200 -> $out"; failures=$((failures + 1)); fi
out="$( (env_main FAKE_ENV_CODE=404 bash "$envcheck" play-production) 2>&1 )" && rc=0 || rc=$?
if [ "$rc" -ne 0 ] && grep -q "::error::" <<<"$out" && grep -q "HTTP 404" <<<"$out"; then echo "ok: environment main refuses HTTP 404 (missing environment)"; else echo "FAIL: environment main 404 -> $out"; failures=$((failures + 1)); fi
out="$( (env_main FAKE_ENV_CODE=200 FAKE_POL_JSON="$fx/pol_main_dev.json" bash "$envcheck" play-production) 2>&1 )" && rc=0 || rc=$?
if [ "$rc" -ne 0 ] && grep -q "must deploy from main only" <<<"$out"; then echo "ok: environment main refuses main plus dev"; else echo "FAIL: environment main main+dev -> $out"; failures=$((failures + 1)); fi
out="$( (env_main FAKE_ENV_CODE=200 FAKE_POL_CODE=403 bash "$envcheck" play-production) 2>&1 )" && rc=0 || rc=$?
if [ "$rc" -ne 0 ] && grep -q "HTTP 403" <<<"$out"; then echo "ok: environment main refuses when the policy list is unreadable (fail closed)"; else echo "FAIL: environment main policy 403 -> $out"; failures=$((failures + 1)); fi
out="$( (env_main FAKE_ENV_CODE=200 FAKE_ENV_JSON="$fx/env_no_custom.json" bash "$envcheck" play-production) 2>&1 )" && rc=0 || rc=$?
if [ "$rc" -ne 0 ] && grep -q "::error::" <<<"$out"; then echo "ok: environment main refuses all-branches environment"; else echo "FAIL: environment main all-branches -> $out"; failures=$((failures + 1)); fi
out="$( (env_main FAKE_ENV_CODE=200 FAKE_ENV_JSON="$fx/env_internal_ok.json" FAKE_POL_JSON="$fx/pol_main_dev.json" bash "$envcheck" play-internal) 2>&1 )" && rc=0 || rc=$?
if [ "$rc" -eq 0 ] && grep -q "deploys from dev and main only" <<<"$out"; then echo "ok: environment play-internal accepts dev and main only, no reviewer"; else echo "FAIL: environment play-internal dev+main -> $out"; failures=$((failures + 1)); fi
out="$( (env_main FAKE_ENV_CODE=200 FAKE_ENV_JSON="$fx/env_internal_ok.json" FAKE_POL_JSON="$fx/pol_main.json" bash "$envcheck" play-internal) 2>&1 )" && rc=0 || rc=$?
if [ "$rc" -ne 0 ] && grep -q "must deploy from dev and main only" <<<"$out"; then echo "ok: environment play-internal refuses main only (dev missing)"; else echo "FAIL: environment play-internal main only -> $out"; failures=$((failures + 1)); fi
out="$( (env_main FAKE_ENV_CODE=200 FAKE_ENV_JSON="$fx/env_internal_ok.json" FAKE_POL_JSON="$fx/pol_three.json" bash "$envcheck" play-internal) 2>&1 )" && rc=0 || rc=$?
if [ "$rc" -ne 0 ] && grep -q "::error::" <<<"$out"; then echo "ok: environment play-internal refuses a third branch"; else echo "FAIL: environment play-internal three branches -> $out"; failures=$((failures + 1)); fi
out="$( (env_main FAKE_ENV_CODE=200 FAKE_ENV_JSON="$fx/env_internal_ok.json" FAKE_POL_JSON="$fx/pol_main_dev.json" FAKE_POL_CODE=403 bash "$envcheck" play-internal) 2>&1 )" && rc=0 || rc=$?
if [ "$rc" -ne 0 ] && grep -q "HTTP 403" <<<"$out"; then echo "ok: environment play-internal refuses when the policy list is unreadable"; else echo "FAIL: environment play-internal policy 403 -> $out"; failures=$((failures + 1)); fi
out="$( (env_main FAKE_ENV_CODE=200 bash "$envcheck" play-foo) 2>&1 )" && rc=0 || rc=$?
if [ "$rc" -ne 0 ] && grep -q "No branch expectation for environment 'play-foo'" <<<"$out"; then echo "ok: environment play-foo (unknown) refused before any API call"; else echo "FAIL: environment unknown name -> $out"; failures=$((failures + 1)); fi
out="$( (env_main FAKE_ENV_CODE=200 FAKE_ENV_JSON="$fx/env_internal_bypass.json" bash "$envcheck" play-internal) 2>&1 )" && rc=0 || rc=$?
if [ "$rc" -ne 0 ] && grep -q "::error::" <<<"$out"; then echo "ok: environment play-internal refuses admin bypass on"; else echo "FAIL: environment play-internal bypass -> $out"; failures=$((failures + 1)); fi
out="$( (env -u GH_TOKEN bash "$envcheck" play-production) 2>&1 )" && rc=0 || rc=$?
if [ "$rc" -ne 0 ] && grep -q "::error::" <<<"$out"; then echo "ok: environment main refuses without GH_TOKEN"; else echo "FAIL: environment main without token -> $out"; failures=$((failures + 1)); fi

# ── Reviewer gate: play-production and play-release refuse an environment with no required reviewer ──
for envn in play-production play-release; do
  out="$( (env_main FAKE_ENV_CODE=200 FAKE_ENV_JSON="$fx/env_no_reviewer.json" bash "$envcheck" "$envn") 2>&1 )" && rc=0 || rc=$?
  if [ "$rc" -ne 0 ] && grep -q "no required reviewer" <<<"$out"; then echo "ok: $envn refused with 'no required reviewer'"; else echo "FAIL: $envn without reviewer -> $out"; failures=$((failures + 1)); fi
done

# Mutation: the same script with reviewer=yes changed to reviewer=no must accept the no-reviewer environment.
# That acceptance is exactly what the refusal test above guards against, so the mutant proves the test has teeth.
mut="$fx/mut"; mkdir -p "$mut"
sed 's/reviewer=yes; branches=main/reviewer=no; branches=main/' "$envcheck" > "$mut/play_environment_check.sh"
if [ "$(grep -c 'reviewer=no; branches=main' "$mut/play_environment_check.sh")" -ne 1 ]; then
  echo "FAIL: mutation did not change the reviewer case line (expected one line naming play-production and play-release)"; failures=$((failures + 1))
else
  out="$( (env_main FAKE_ENV_CODE=200 FAKE_ENV_JSON="$fx/env_no_reviewer.json" bash "$mut/play_environment_check.sh" play-production) 2>&1 )" && rc=0 || rc=$?
  if [ "$rc" -eq 0 ]; then echo "ok: mutant reviewer=no accepts a reviewer-less environment, which the refusal test above would catch"; else echo "FAIL: mutant did not accept (test would not catch it): $out"; failures=$((failures + 1)); fi
fi

# ── Ref/track rule in play-release.yml: runs the real check-ref run block (extracted from the workflow, not a copy) ──
wf="$here/../../.github/workflows/play-release.yml"
refrun="$fx/check-ref.sh"
awk '
  /^      - name: Refuse other refs and tracks/ {inblk=1; grab=0; next}
  inblk && /^        run: \|/ {grab=1; next}
  grab && /^      [^ ]/ {exit}
  grab && /^  [^ ]/ {exit}
  grab { sub(/^          /, ""); print }
' "$wf" > "$refrun"
if ! grep -q 'case "\$REF:\$TRACK" in' "$refrun"; then
  echo "FAIL: could not extract the check-ref run block from play-release.yml"; failures=$((failures + 1))
else
  # expect_ref <ok|refused> <label> <ref> <track>
  expect_ref() {
    local want="$1" label="$2" ref="$3" track="$4" out rc
    out="$(env REF="$ref" TRACK="$track" bash "$refrun" 2>&1)" && rc=0 || rc=$?
    if [ "$want" = ok ] && [ "$rc" -ne 0 ]; then echo "FAIL (refused, expected ok): $label ($ref $track) -> $out"; failures=$((failures + 1)); return; fi
    if [ "$want" = refused ]; then
      if [ "$rc" -eq 0 ]; then echo "FAIL (accepted, expected refusal): $label ($ref $track)"; failures=$((failures + 1)); return; fi
      if ! grep -q '::error::' <<<"$out"; then echo "FAIL (no ::error::): $label ($ref $track)"; failures=$((failures + 1)); return; fi
    fi
    echo "ok: ref/track $want: $label"
  }
  expect_ref ok "dev + internal (candidate)" refs/heads/dev internal
  expect_ref refused "dev + alpha" refs/heads/dev alpha
  expect_ref ok "main + internal (hotfix)" refs/heads/main internal
  expect_ref ok "main + alpha" refs/heads/main alpha
  expect_ref refused "feature branch + internal" refs/heads/feature/x internal
  expect_ref refused "tag + internal" refs/tags/v0.1.28 internal
  expect_ref refused "lookalike devx + internal" refs/heads/devx internal
  expect_ref refused "lookalike main-hotfix + internal" refs/heads/main-hotfix internal
  expect_ref refused "nested dev/x + internal" refs/heads/dev/x internal
  expect_ref refused "pull request merge ref + internal" refs/pull/12/merge internal
  expect_ref refused "main + beta (not on the path)" refs/heads/main beta
  expect_ref refused "main + production track" refs/heads/main production
  expect_ref refused "dev + empty track" refs/heads/dev ""
  expect_ref refused "empty ref + internal" "" internal
fi

if [ "$failures" -ne 0 ]; then
  echo "$failures check(s) failed"
  exit 1
fi
echo "All play_promote_plan.sh guard checks passed."

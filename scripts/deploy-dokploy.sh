#!/usr/bin/env bash
# Triggers or joins a Dokploy Git-source deployment for the checked-out commit,
# waits for it to finish, and optionally verifies the public readiness endpoint.
# Intended to run from .github/workflows/deploy.yml.
#
# Usage: deploy-dokploy.sh [health-url]
# Env:   DOKPLOY_URL, DOKPLOY_API_KEY, DOKPLOY_APPLICATION_ID, GITHUB_SHA
# Optional env: CF_ACCESS_DOKPLOY_CLIENT_ID, CF_ACCESS_DOKPLOY_CLIENT_SECRET,
#               GITHUB_REF_NAME, GITHUB_EVENT_NAME, GITHUB_RUN_ATTEMPT
set -euo pipefail

health_url="${1:-}"
if [[ -n "${health_url}" && ! "${health_url}" =~ ^https://[A-Za-z0-9.-]+(:[0-9]+)?(/.*)?$ ]]; then
  echo "::error::Health URL must be a valid HTTPS URL" >&2
  exit 1
fi

: "${DOKPLOY_URL:?Missing DOKPLOY_URL}"
: "${DOKPLOY_API_KEY:?Missing DOKPLOY_API_KEY}"
: "${DOKPLOY_APPLICATION_ID:?Missing DOKPLOY_APPLICATION_ID}"
: "${GITHUB_SHA:?Missing GITHUB_SHA}"

if [[ ! "${GITHUB_SHA}" =~ ^[0-9a-fA-F]{7,64}$ ]]; then
  echo "::error::GITHUB_SHA must be a valid hexadecimal Git commit SHA" >&2
  exit 1
fi

dokploy_base="${DOKPLOY_URL%/}"
if [[ ! "${dokploy_base}" =~ ^https://[A-Za-z0-9.-]+(:[0-9]+)?$ ]]; then
  echo "::error::DOKPLOY_URL must be a valid HTTPS origin" >&2
  exit 1
fi

access_id="${CF_ACCESS_DOKPLOY_CLIENT_ID:-}"
access_secret="${CF_ACCESS_DOKPLOY_CLIENT_SECRET:-}"
if [[ -n "${access_id}" && -z "${access_secret}" ]] || [[ -z "${access_id}" && -n "${access_secret}" ]]; then
  echo "::error::Cloudflare Access client ID and secret must be configured together" >&2
  exit 1
fi

api="${dokploy_base}/api"
event_name="${GITHUB_EVENT_NAME:-push}"
run_attempt="${GITHUB_RUN_ATTEMPT:-1}"
short_sha="${GITHUB_SHA:0:12}"

dokploy_headers() {
  printf 'x-api-key: %s\n' "${DOKPLOY_API_KEY}"
  if [[ -n "${access_id}" ]]; then
    printf 'CF-Access-Client-Id: %s\nCF-Access-Client-Secret: %s\n' \
      "${access_id}" "${access_secret}"
  fi
}

dokploy_get() {
  local route="$1" reply metadata http_status content_type media body
  local curl_status=0 json_body=unchecked
  reply="$(dokploy_headers | curl -q -s --connect-timeout 10 --max-time 30 -H @- \
    --write-out $'\n%{http_code}\t%{content_type}' "${api}/${route}")" || curl_status=$?
  metadata="${reply##*$'\n'}"
  http_status="${metadata%%$'\t'*}"
  [[ "${http_status}" =~ ^[0-9]{3}$ ]] || http_status=unavailable
  content_type="${metadata#*$'\t'}"
  case "${content_type,,}" in
    application/json|application/json\;*) media=json ;;
    '') media=missing ;;
    *) media=non-json ;;
  esac
  body="${reply%$'\n'*}"
  if [[ "${curl_status}" == 0 && "${http_status}" == 200 && "${media}" == json ]]; then
    if jq -es 'length == 1 and (.[0] | type == "object" or type == "array")' <<<"${body}" >/dev/null 2>&1; then
      printf '%s' "${body}"
      return 0
    fi
    json_body=invalid
  fi
  printf 'Dokploy %s read failed: curl=%s HTTP=%s media=%s body=%s\n' \
    "${route%%\?*}" "${curl_status}" "${http_status}" "${media}" "${json_body}" >&2
  return 1
}

dokploy_post() {
  local route="$1" payload="$2" reply metadata http_status content_type media body
  local curl_status=0
  reply="$(dokploy_headers | curl -q -s --connect-timeout 10 --max-time 30 -H @- \
    -H 'content-type: application/json' -X POST --data-binary "${payload}" \
    --write-out $'\n%{http_code}\t%{content_type}' "${api}/${route}")" || curl_status=$?
  metadata="${reply##*$'\n'}"
  http_status="${metadata%%$'\t'*}"
  [[ "${http_status}" =~ ^[0-9]{3}$ ]] || http_status=unavailable
  content_type="${metadata#*$'\t'}"
  case "${content_type,,}" in
    application/json|application/json\;*) media=json ;;
    '') media=empty ;;
    *) media=non-json ;;
  esac
  body="${reply%$'\n'*}"
  if [[ "${curl_status}" == 0 && "${http_status}" =~ ^2[0-9]{2}$ && "${media}" != non-json ]]; then
    printf '%s' "${body}"
    return 0
  fi
  printf 'Dokploy %s write failed: curl=%s HTTP=%s media=%s\n' \
    "${route}" "${curl_status}" "${http_status}" "${media}" >&2
  return 1
}

read_deployments() {
  local rows
  rows="$(dokploy_get "deployment.all?applicationId=${DOKPLOY_APPLICATION_ID}")" || return 1
  if ! jq -e 'type == "array"' <<<"${rows}" >/dev/null 2>&1; then
    echo "Dokploy deployment.all returned non-array JSON" >&2
    return 1
  fi
  printf '%s' "${rows}"
}

find_active_same_sha() {
  jq -r --arg sha "${GITHUB_SHA}" '
    [.[] | select((.status // "") as $s | ($s == "done" or $s == "error" or $s == "cancelled") | not)
         | select((.description // "") | contains($sha))]
    | sort_by(.createdAt // "") | last | .deploymentId // empty'
}

find_any_active() {
  jq -r '
    [.[] | select((.status // "") as $s | ($s == "done" or $s == "error" or $s == "cancelled") | not)]
    | sort_by(.createdAt // "") | last | .deploymentId // empty'
}

latest_same_sha_status() {
  jq -r --arg sha "${GITHUB_SHA}" '
    sort_by(.createdAt // "") | last
    | select(. != null and ((.description // "") | contains($sha)))
    | .status // empty'
}

wait_for_deployment() {
  local dep_id="$1"
  local fail_on_error="$2"
  local read_failures=0
  local rows status

  printf '::add-mask::%s\n' "${dep_id}"
  while true; do
    if rows="$(read_deployments)"; then
      read_failures=0
      status="$(jq -r --arg id "${dep_id}" '[.[] | select(.deploymentId == $id)] | last | .status // ""' <<<"${rows}")"
    else
      read_failures=$((read_failures + 1))
      if ((read_failures >= 3)); then
        echo "::error::Failed to read Dokploy deployment status 3 times in a row" >&2
        exit 1
      fi
      status="unreadable"
    fi

    case "${status}" in
      done)
        return 0
        ;;
      error|cancelled)
        if [[ "${fail_on_error}" == "true" ]]; then
          echo "::error::Dokploy deployment failed (status=${status})" >&2
          exit 1
        fi
        return 0
        ;;
    esac

    if ((SECONDS >= deploy_deadline)); then
      echo "::error::Dokploy deployment timed out after 20 minutes (status=${status:-missing})" >&2
      exit 1
    fi
    sleep 10
  done
}

application="$(dokploy_get "application.one?applicationId=${DOKPLOY_APPLICATION_ID}")"
if ! jq -e --arg expected "${DOKPLOY_APPLICATION_ID}" '.applicationId == $expected' <<<"${application}" >/dev/null 2>&1; then
  echo "::error::Dokploy returned a mismatched application record" >&2
  exit 1
fi

current_source="$(jq -r '.sourceType // ""' <<<"${application}")"
if [[ "${current_source}" != "github" ]]; then
  echo "::error::Expected Dokploy application sourceType=github (found ${current_source:-missing})" >&2
  exit 1
fi

configured_branch="$(jq -r '.branch // ""' <<<"${application}")"
if [[ -n "${GITHUB_REF_NAME:-}" && -n "${configured_branch}" && "${configured_branch}" != "${GITHUB_REF_NAME}" ]]; then
  echo "::error::Dokploy application branch (${configured_branch}) does not match ref (${GITHUB_REF_NAME})" >&2
  exit 1
fi

auto_deploy="$(jq -r '.autoDeploy // false' <<<"${application}")"
has_build_server="$(jq -r 'if (.buildServerId // "") != "" then "true" else "false" end' <<<"${application}")"
echo "Dokploy application verified: sourceType=${current_source} branch=${configured_branch:-unset} autoDeploy=${auto_deploy} buildServerAssigned=${has_build_server}"

deploy_deadline=$((SECONDS + 1200))
target_deployment_id=""
already_done=false
grace_checked=false

while true; do
  deployments="$(read_deployments)"

  same_sha_active="$(find_active_same_sha <<<"${deployments}")"
  if [[ -n "${same_sha_active}" ]]; then
    echo "Joining active Dokploy deployment for commit ${short_sha}"
    target_deployment_id="${same_sha_active}"
    break
  fi

  other_active="$(find_any_active <<<"${deployments}")"
  if [[ -n "${other_active}" ]]; then
    echo "Waiting for an in-progress Dokploy deployment to finish before checking commit ${short_sha}"
    wait_for_deployment "${other_active}" false
    continue
  fi

  if [[ "${event_name}" != "workflow_dispatch" ]]; then
    same_sha_status="$(latest_same_sha_status <<<"${deployments}")"
    if [[ "${same_sha_status}" == "done" ]]; then
      echo "Latest Dokploy deployment already completed for commit ${short_sha} (status=done)"
      already_done=true
      break
    fi
    if [[ ( "${same_sha_status}" == "error" || "${same_sha_status}" == "cancelled" ) && "${run_attempt}" == "1" ]]; then
      echo "::error::Latest Dokploy deployment for commit ${short_sha} failed (status=${same_sha_status})" >&2
      exit 1
    fi

    if [[ "${auto_deploy}" == "true" && "${run_attempt}" == "1" && "${grace_checked}" == "false" ]]; then
      grace_checked=true
      grace_read_failures=0
      for _ in 1 2 3; do
        sleep 5
        if ! next_deployments="$(read_deployments)"; then
          grace_read_failures=$((grace_read_failures + 1))
          if ((grace_read_failures >= 3)); then
            echo "::error::Failed to read Dokploy deployments 3 times in a row during auto-deploy check" >&2
            exit 1
          fi
          continue
        fi
        deployments="${next_deployments}"
        grace_read_failures=0
        same_sha_active="$(find_active_same_sha <<<"${deployments}")"
        if [[ -n "${same_sha_active}" ]]; then
          echo "Joining auto-triggered Dokploy deployment for commit ${short_sha}"
          target_deployment_id="${same_sha_active}"
          break
        fi
        other_active="$(find_any_active <<<"${deployments}")"
        if [[ -n "${other_active}" ]]; then
          break
        fi
        same_sha_status="$(latest_same_sha_status <<<"${deployments}")"
        if [[ -n "${same_sha_status}" ]]; then
          break
        fi
      done
      if [[ -n "${target_deployment_id}" ]]; then
        break
      fi
      if [[ -n "${other_active}" || -n "${same_sha_status}" ]]; then
        continue
      fi
    fi
  fi

  before_ids="$(jq -c '[.[] | .deploymentId]' <<<"${deployments}")"
  deploy_body="$(jq -nc \
    --arg id "${DOKPLOY_APPLICATION_ID}" \
    --arg title "GitHub Actions deploy (${GITHUB_REF_NAME:-git} ${short_sha})" \
    --arg desc "Commit: ${GITHUB_SHA}" \
    '{applicationId: $id, title: $title, description: $desc}')"

  deployment_response="$(dokploy_post application.deploy "${deploy_body}")"
  echo "Triggered Dokploy Git deployment for commit ${short_sha}"

  target_deployment_id="$(jq -rs 'select(length == 1) | .[0].deploymentId? | select(type == "string" and length > 0)' <<<"${deployment_response}" 2>/dev/null || true)"
  if [[ -z "${target_deployment_id}" ]]; then
    read_failures=0
    while [[ -z "${target_deployment_id}" ]]; do
      if ((SECONDS >= deploy_deadline)); then
        echo "::error::Timed out waiting for triggered Dokploy deployment row to appear" >&2
        exit 1
      fi
      sleep 5
      if deployments="$(read_deployments)"; then
        read_failures=0
        target_deployment_id="$(jq -r --argjson before "${before_ids}" --arg sha "${GITHUB_SHA}" '
          [.[] | select((.deploymentId as $id | $before | index($id)) | not)]
          | sort_by(.createdAt // "")
          | (map(select((.description // "") | contains($sha))) | last) // last
          | .deploymentId // empty' <<<"${deployments}")"
      else
        read_failures=$((read_failures + 1))
        if ((read_failures >= 3)); then
          echo "::error::Failed to read Dokploy deployments 3 times in a row while awaiting new row" >&2
          exit 1
        fi
      fi
    done
  fi
  break
done

if [[ "${already_done}" != "true" ]]; then
  wait_for_deployment "${target_deployment_id}" true
  echo "Dokploy deployment finished (status=done)"
fi

unset DOKPLOY_API_KEY CF_ACCESS_DOKPLOY_CLIENT_ID CF_ACCESS_DOKPLOY_CLIENT_SECRET DOKPLOY_URL DOKPLOY_APPLICATION_ID access_id access_secret

if [[ -z "${health_url}" ]]; then
  exit 0
fi

required_streak=3
streak=0
health_deadline=$((SECONDS + 300))
while ((streak < required_streak)); do
  body="$(curl -q -fsS --connect-timeout 10 --max-time 15 -H 'cache-control: no-cache' "${health_url}" 2>/dev/null || true)"
  if jq -e '.status == "UP"' <<<"${body}" >/dev/null 2>&1; then
    streak=$((streak + 1))
  else
    streak=0
  fi
  ((streak >= required_streak)) && break
  if ((SECONDS >= health_deadline)); then
    echo "::error::Public health check failed to return UP at ${health_url}" >&2
    exit 1
  fi
  sleep 5
done
echo "Health check passed (${required_streak} consecutive UP responses at ${health_url})"

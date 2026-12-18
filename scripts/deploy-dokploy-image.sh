#!/usr/bin/env bash
# Points one Dokploy application at an immutable container image digest and
# deploys it. Intended to run from .github/workflows/deploy.yml.
#
# Usage: deploy-dokploy-image.sh <image-ref-with-digest> [health-url]
# Env:   DOKPLOY_URL, DOKPLOY_API_KEY, DOKPLOY_APPLICATION_ID, GITHUB_SHA
# Optional env: CF_ACCESS_DOKPLOY_CLIENT_ID, CF_ACCESS_DOKPLOY_CLIENT_SECRET,
#               GITHUB_RUN_ID, GITHUB_RUN_ATTEMPT
set -euo pipefail

image_ref="${1:?Missing immutable image reference}"
health_url="${2:-}"

if [[ "${image_ref}" != *@* ]]; then
  echo "::error::Dokploy deployment requires an immutable image digest reference" >&2
  exit 1
fi
digest_part="${image_ref##*@}"
if [[ ! "${digest_part}" =~ ^sha256:[a-f0-9]{64}$ ]]; then
  echo "::error::Dokploy deployment requires a valid sha256 image digest" >&2
  exit 1
fi

: "${DOKPLOY_URL:?Missing DOKPLOY_URL}"
: "${DOKPLOY_API_KEY:?Missing DOKPLOY_API_KEY}"
: "${DOKPLOY_APPLICATION_ID:?Missing DOKPLOY_APPLICATION_ID}"
: "${GITHUB_SHA:?Missing GITHUB_SHA}"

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
  local route="$1" payload="$2" response status curl_status=0
  response="$(dokploy_headers | curl -q -s --connect-timeout 10 --max-time 30 -H @- \
    -H 'content-type: application/json' -X POST --data-binary "${payload}" \
    --write-out $'\n%{http_code}' "${api}/${route}")" || curl_status=$?
  status="${response##*$'\n'}"
  [[ "${status}" =~ ^[0-9]{3}$ ]] || status=unavailable
  if [[ "${curl_status}" != 0 || "${status}" != 200 ]]; then
    printf 'Dokploy %s write failed: curl=%s HTTP=%s\n' "${route}" "${curl_status}" "${status}" >&2
    return 1
  fi
  printf '%s' "${response%$'\n'*}"
}

application="$(dokploy_get "application.one?applicationId=${DOKPLOY_APPLICATION_ID}")"
if ! jq -e --arg expected "${DOKPLOY_APPLICATION_ID}" '.applicationId == $expected' <<<"${application}" >/dev/null 2>&1; then
  echo "::error::Dokploy returned a mismatched application record" >&2
  exit 1
fi

current_image="$(jq -r '.dockerImage // ""' <<<"${application}")"
current_source="$(jq -r '.sourceType // ""' <<<"${application}")"
current_auto_deploy="$(jq -r '.autoDeploy' <<<"${application}")"
current_build_server="$(jq -r '.buildServerId // ""' <<<"${application}")"
labels_swarm="$(jq -c '.labelsSwarm // {}' <<<"${application}")"

# Preserve existing Swarm labels, update otel.service.version to the deployed commit,
# and resolve any Git-only ${DOKPLOY_SOURCE_REVISION} placeholder before image deploy.
target_labels="$(jq -c --arg sha "${GITHUB_SHA}" \
  '. + {"otel.service.version": $sha}
   | with_entries(if .value == "${DOKPLOY_SOURCE_REVISION}" then .value = $sha else . end)' <<<"${labels_swarm}")"

echo "Dokploy application before update: sourceType=${current_source} autoDeploy=${current_auto_deploy} buildServerAssigned=$([[ -n "${current_build_server}" ]] && echo true || echo false)"

# For Docker image sources, Swarm must authenticate through the attached registryId
# with no application-level username/password/registryUrl override.
if ! jq -e '.registryId != null and .username == null and .password == null and .registryUrl == null' <<<"${application}" >/dev/null; then
  echo "::error::Dokploy application must pull through registryId with no application-level registry credentials" >&2
  exit 1
fi

if [[ "${current_source}" != "docker" || "${current_image}" != "${image_ref}" || "${current_auto_deploy}" != "false" || -n "${current_build_server}" || "${labels_swarm}" != "${target_labels}" ]]; then
  update_body="$(jq -nc \
    --arg id "${DOKPLOY_APPLICATION_ID}" \
    --arg image "${image_ref}" \
    --arg expected "${current_image}" \
    --argjson labels "${labels_swarm}" \
    --argjson target "${target_labels}" \
    '{applicationId: $id, sourceType: "docker", dockerImage: $image, autoDeploy: false, buildServerId: null, labelsSwarm: $target}
     + (if $expected == "" then {} else {expectedDockerImage: $expected, expectedLabelsSwarm: $labels} end)')"
  update_reply="$(dokploy_post application.update "${update_body}")"
  if ! jq -es 'length == 1 and .[0] == true' <<<"${update_reply}" >/dev/null 2>&1; then
    echo "::error::Dokploy did not acknowledge application.update" >&2
    exit 1
  fi
  echo "Dokploy application updated to sourceType=docker, autoDeploy=false, buildServerId=null"
fi

# Mint an idempotency key per GitHub Actions run/attempt so retries in one attempt
# stay idempotent while manual reruns trigger a fresh deployment.
deployment_key="$(jq -cS \
  --arg image "${image_ref}" \
  --argjson labels "${target_labels}" \
  --arg run_id "${GITHUB_RUN_ID:-}" \
  --arg attempt "${GITHUB_RUN_ATTEMPT:-1}" \
  '{image: $image, labels: $labels, env: (.env // ""), runId: $run_id, runAttempt: $attempt}' <<<"${application}" | sha256sum | cut -d ' ' -f 1)"

deploy_body="$(jq -nc \
  --arg id "${DOKPLOY_APPLICATION_ID}" \
  --arg image "${image_ref}" \
  --arg key "${deployment_key}" \
  --argjson labels "${target_labels}" \
  '{applicationId: $id, expectedDockerImage: $image, expectedLabelsSwarm: $labels, idempotencyKey: $key}')"

deployment_response="$(dokploy_post application.deploy "${deploy_body}")"
if ! deployment_id="$(jq -ers 'select(length == 1) | .[0].deploymentId | select(type == "string" and length > 0)' <<<"${deployment_response}" 2>/dev/null)"; then
  echo "::error::Dokploy application.deploy reply did not contain a deploymentId" >&2
  exit 1
fi
printf '::add-mask::%s\n' "${deployment_id}"
echo "Dokploy deployment submitted"

deadline=$((SECONDS + 1200))
while true; do
  status="$(dokploy_get "deployment.all?applicationId=${DOKPLOY_APPLICATION_ID}" |
    jq -r --arg id "${deployment_id}" '.[] | select(.deploymentId == $id) | .status')" || status="unreadable"
  case "${status}" in
    done) break ;;
    error|cancelled)
      echo "::error::Dokploy deployment failed (status=${status})" >&2
      exit 1
      ;;
  esac
  if ((SECONDS >= deadline)); then
    echo "::error::Dokploy deployment timed out after 20 minutes (status=${status:-missing})" >&2
    exit 1
  fi
  sleep 5
done
echo "Dokploy deployment finished (status=done)"

unset DOKPLOY_API_KEY CF_ACCESS_DOKPLOY_CLIENT_ID CF_ACCESS_DOKPLOY_CLIENT_SECRET DOKPLOY_URL DOKPLOY_APPLICATION_ID access_id access_secret

if [[ -z "${health_url}" ]]; then
  exit 0
fi

required_streak=3
streak=0
deadline=$((SECONDS + 300))
while ((streak < required_streak)); do
  body="$(curl -q -fsS --connect-timeout 10 --max-time 15 -H 'cache-control: no-cache' "${health_url}" 2>/dev/null || true)"
  if jq -e '.status == "UP"' <<<"${body}" >/dev/null 2>&1; then
    streak=$((streak + 1))
  else
    streak=0
  fi
  ((streak >= required_streak)) && break
  if ((SECONDS >= deadline)); then
    echo "::error::Public health check failed to return UP at ${health_url}" >&2
    exit 1
  fi
  sleep 5
done
echo "Health check passed (${required_streak} consecutive UP responses at ${health_url})"

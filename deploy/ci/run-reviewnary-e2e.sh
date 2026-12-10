#!/usr/bin/env bash
set -euo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo"
expected="${1:?expected Git revision is required}"
out="${2:?evidence output directory is required}"
actual="$(git rev-parse HEAD)"
[[ "$expected" == "$actual" ]] || { echo "Checkout revision mismatch" >&2; exit 1; }
if [[ -n "$(git status --porcelain --untracked-files=all -- backend frontend agent-runtime contracts docker-compose.yml deploy/ci)" ]]; then
  echo "Application build inputs differ from the checkout revision" >&2
  exit 1
fi

gh_run_id=""
gh_run_attempt=""
gh_event_name=""
if [[ "${GITHUB_ACTIONS:-}" == "true" ]]; then
  gh_run_id="${GITHUB_RUN_ID:-}"
  gh_run_attempt="${GITHUB_RUN_ATTEMPT:-}"
  gh_event_name="${GITHUB_EVENT_NAME:-}"
  [[ "$gh_run_id" =~ ^[1-9][0-9]*$ ]] || { echo "GITHUB_RUN_ID must be a positive integer" >&2; exit 1; }
  [[ "$gh_run_attempt" =~ ^[1-9][0-9]*$ ]] || { echo "GITHUB_RUN_ATTEMPT must be a positive integer" >&2; exit 1; }
fi

mkdir -p "$out"
out="$(cd "$out" && pwd)"
project="reviewnary-e2e-$(date +%s)-$$"
docker_cli=(env -i "PATH=$PATH" "HOME=$HOME")
compose=("${docker_cli[@]}" "REVIEWNARY_E2E_REVISION=$expected"
        docker compose --env-file /dev/null --project-name "$project"
        -f docker-compose.yml -f deploy/ci/reviewnary-e2e.compose.yml)

stage="compose-up"
finish() {
  local code=$1
  trap - EXIT
  "${compose[@]}" ps -a > "$out/services.txt" 2>&1 || true
  "${compose[@]}" down --volumes --remove-orphans >/dev/null || {
    if [[ "$code" == 0 ]]; then
      code=1
      stage="cleanup"
    fi
  }
  python3 - "$out" "$expected" "$code" "$stage" \
    "$gh_run_id" "$gh_run_attempt" "$gh_event_name" <<'PY'
import json
from pathlib import Path
import sys

out, revision, code, stage, run_id, run_attempt, event_name = sys.argv[1:]
receipt = {
    "revision": revision,
    "environment": "ephemeral-compose",
    "scenario": "Protected route, synthetic signup, and channel setup",
    "outcome": "passed" if code == "0" else "failed",
    "stage": stage,
}
if run_id:
    receipt["github"] = {
        "run_id": int(run_id),
        "run_attempt": int(run_attempt),
        "event_name": event_name or None,
    }
Path(out, "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
PY
  printf '### ReviewNary E2E\n\n- Revision: `%s`\n- Stage: `%s`\n- Exit: `%s`\n' \
    "$expected" "$stage" "$code" >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
  exit "$code"
}
trap 'finish $?' EXIT

"${compose[@]}" up --build --wait --wait-timeout 240

stage="deployed-revision"
for service in backend agent-runtime frontend; do
  container="$("${compose[@]}" ps -q "$service")"
  image="$("${docker_cli[@]}" docker inspect --format '{{.Image}}' "$container")"
  revision="$("${docker_cli[@]}" docker image inspect \
    --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$image")"
  [[ "$revision" == "$expected" ]] || { echo "Revision mismatch for $service" >&2; exit 1; }
done

stage="service-readiness"
for url in 'http://127.0.0.1:18080/health' 'http://127.0.0.1:18787/ready' 'http://127.0.0.1:15173/'; do
  curl --fail --silent --show-error --retry 15 --retry-connrefused --retry-delay 2 --max-time 5 "$url" >/dev/null
done

stage="browser-scenario"
node deploy/ci/reviewnary-smoke.mjs "$out"
stage="complete"

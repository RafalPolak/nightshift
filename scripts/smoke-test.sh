#!/usr/bin/env bash
# Builds and starts the whole system from nothing, closes both sample days and compares the results with
# docs/example-output. It uses containers, ports and a data directory of its own and removes them at the end.
set -euo pipefail
cd "$(dirname "$0")/.."

export COMPOSE_PROJECT_NAME=nightshift-smoke NIGHTSHIFT_PORT="${SMOKE_PORT:-18185}" NIGHTSHIFT_DB_PORT="${SMOKE_DB_PORT:-15539}"
export NIGHTSHIFT_DATA_DIR=./runtime/smoke NIGHTSHIFT_END_OF_DAY_CRON=-
# Only for this test. They take precedence over a file named .env.
NIGHTSHIFT_DB_PASSWORD="$(od -An -N24 -tx1 /dev/urandom | tr -d ' \n')"
GRAFANA_ADMIN_PASSWORD="$NIGHTSHIFT_DB_PASSWORD"
export NIGHTSHIFT_DB_PASSWORD GRAFANA_ADMIN_PASSWORD

clean_up() {
  # The files belong to the user of the container, so a container removes them.
  docker compose run --rm --no-deps -T --entrypoint sh seed -c 'rm -rf /data/* /data/.seeded' >/dev/null 2>&1 || true
  docker compose --profile '*' down --volumes --remove-orphans >/dev/null 2>&1 || true
  rmdir runtime/smoke runtime 2>/dev/null || true
}
finish() {
  code=$?
  if [ $code -ne 0 ]; then
    echo "FAILED. The last lines of the log:" >&2
    docker compose logs --no-log-prefix --tail 30 nightshift >&2 || true
  fi
  clean_up
  exit $code
}
clean_up
trap finish EXIT

echo "== Start"
docker compose up -d --build --wait --quiet-pull nightshift

echo "== Close both days"
scripts/run-eod.sh 2026-12-16
scripts/run-eod.sh 2026-12-17

echo "== Compare the results"
diff -r docs/example-output runtime/smoke/outbox
echo "All files are as documented"

echo "== Command line: a completed day is refused"
code=0
docker compose run --rm -T nightshift run endOfDayCloseJob 2026-12-17 >/dev/null 2>&1 || code=$?
[ $code -eq 2 ] || { echo "Expected exit code 2 but got $code" >&2; exit 1; }

echo "== Metrics and logs"
# Not "grep -q": it stops reading at the first match, and then the command before it can fail.
curl -sSf "http://127.0.0.1:$NIGHTSHIFT_PORT/actuator/prometheus" | grep '^spring_batch_job_seconds_count' >/dev/null
docker compose logs --no-log-prefix nightshift | grep '"storeId":"0003"' >/dev/null

echo "PASSED"

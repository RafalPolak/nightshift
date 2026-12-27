#!/usr/bin/env bash
# Closes a business day and waits for the result.
#
#   scripts/run-eod.sh 2026-12-17            start, or continue after a failure
#   scripts/run-eod.sh 2026-12-17 --rerun    process a completed day again
#
# Exit code: 0 completed, 1 failed, 2 not started. NIGHTSHIFT_PORT tells where the application is (default 8085).
set -euo pipefail

date="${1:?Usage: run-eod.sh <yyyy-mm-dd> [--rerun]}"
[[ "$date" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]] || { echo "Not a date like 2026-12-17: $date" >&2; exit 2; }
case "${2:-}" in
  "") rerun=false ;;
  --rerun) rerun=true ;;
  *) echo "Unknown option: $2" >&2; exit 2 ;;
esac
api="http://127.0.0.1:${NIGHTSHIFT_PORT:-8085}/api/v1"

# Reads a field of an answer that contains it only once: a text in quotes, or a number, true, false or null.
field() { sed -nE "s/.*\"$1\" ?: ?(\"([^\"]*)\"|([^\",}]+)).*/\\2\\3/p" | head -n 1; }

answer="$(curl -sS -X POST "$api/jobs/endOfDayCloseJob/executions" -H 'Content-Type: application/json' \
  -d "{\"businessDate\":\"$date\",\"rerun\":$rerun}")" \
  || { echo "Not started: the application cannot be reached at $api" >&2; exit 2; }
id="$(field id <<<"$answer")"
if [ -z "$id" ]; then
  echo "Not started: $(field detail <<<"$answer")" >&2
  exit 2
fi

echo "Execution $id is running ..."
while :; do
  # The list shows executions without their steps, which have end times of their own.
  current="$(curl -sS "$api/executions?businessDate=$date&job=endOfDayCloseJob&limit=1")"
  ended="$(field endedAt <<<"$current")"
  [ -n "$ended" ] && [ "$ended" != "null" ] && break
  sleep 1
done

status="$(field status <<<"$current")"
echo "Job: $status, $(field result <<<"$current")"
# The reasons of the steps that have failed.
curl -sS "$api/executions/$id" | { grep -oE '"name":"[^"]*"[^{}]*"problem":"([^"\\]|\\.)*"' || true; } \
  | sed -E 's/^"name":"([^"]*)".*"problem":"(.*)"$/  \1: \2/; s/\\"/"/g'
echo "Business day $date: $(curl -sS "$api/business-days?limit=400" | tr '{' '\n' | grep "\"$date\"" | field status)"
[ "$status" = "COMPLETED" ]

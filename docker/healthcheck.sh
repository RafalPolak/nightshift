#!/usr/bin/env bash
# Asks the application whether it is ready. The image contains neither curl nor wget, and bash can do it as well.
set -euo pipefail
exec 3<>"/dev/tcp/127.0.0.1/${NIGHTSHIFT_PORT:-8080}"
printf 'GET /actuator/health/readiness HTTP/1.0\r\nHost: localhost\r\n\r\n' >&3
grep -q '"status":"UP"' <&3

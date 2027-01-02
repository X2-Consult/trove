#!/usr/bin/env bash
# Starts a Trove image against an empty PostgreSQL and checks that it comes up:
#   - the database migrations run and the server starts,
#   - the health check answers UP, with the image's own version if one is given,
#   - the web app is served,
#   - the server runs as the unprivileged user, not root.
# CI runs it on each image before pushing it, so an image that builds but won't start isn't published.
# The server's log is printed if a check fails.
#
# Usage: scripts/container-startup-check.sh IMAGE [EXPECTED_VERSION]
#   CONTAINER_CLI    docker (the default) or podman
#   STARTUP_TIMEOUT  seconds to wait for the health check (default 300)
set -euo pipefail

image="${1:?Usage: $0 IMAGE [EXPECTED_VERSION]}"
expected_version="${2:-}"
cli="${CONTAINER_CLI:-docker}"
timeout="${STARTUP_TIMEOUT:-300}"
name="trove-startup-check-$$"
db="$name-db"
network="$name"
# Throwaway credentials for a database that only lives as long as this check.
password="$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n')"
passed=false

log() { echo "startup check: $*"; }
fail() {
  echo "::error::Startup check failed: $*" >&2
  exit 1
}

cleanup() {
  if [ "$passed" != true ] && "$cli" container inspect "$name" >/dev/null 2>&1; then
    echo "----- server log (last 300 lines) -----"
    "$cli" logs --tail 300 "$name" 2>&1 || true
    echo "----- end of server log -----"
  fi
  "$cli" rm -f "$name" "$db" >/dev/null 2>&1 || true
  "$cli" network rm "$network" >/dev/null 2>&1 || true
}
trap cleanup EXIT

"$cli" network create "$network" >/dev/null

log "starting PostgreSQL"
"$cli" run -d --name "$db" --network "$network" \
  -e POSTGRES_DB=trove -e POSTGRES_USER=trove -e POSTGRES_PASSWORD="$password" \
  postgres:16-alpine >/dev/null
# Over TCP: while the image sets the database up, it runs a first server on its socket only,
# then restarts it.
for _ in $(seq 1 60); do
  if "$cli" exec "$db" pg_isready -q -h 127.0.0.1 -U trove -d trove; then break; fi
  sleep 1
done
"$cli" exec "$db" pg_isready -q -h 127.0.0.1 -U trove -d trove || fail "PostgreSQL didn't start"

log "starting $image"
started=$(date +%s)
"$cli" run -d --name "$name" --network "$network" -p 127.0.0.1::6060 \
  -e TZ=Etc/UTC \
  -e DATABASE_URL="jdbc:postgresql://$db:5432/trove" \
  -e DATABASE_USERNAME=trove \
  -e DATABASE_PASSWORD="$password" \
  "$image" >/dev/null
port=$("$cli" port "$name" 6060/tcp | head -n 1 | sed 's/.*://')
base="http://127.0.0.1:$port"

health=""
while :; do
  state=$("$cli" container inspect -f '{{.State.Status}}' "$name")
  if [ "$state" != running ]; then
    fail "the server stopped during startup (exit code $("$cli" container inspect -f '{{.State.ExitCode}}' "$name"))"
  fi
  if health=$(curl -fsS --max-time 5 "$base/api/v1/healthcheck" 2>/dev/null); then break; fi
  if [ $(( $(date +%s) - started )) -ge "$timeout" ]; then
    fail "the health check didn't answer within ${timeout}s"
  fi
  sleep 3
done
log "the server answered after $(( $(date +%s) - started ))s"

status=$(printf '%s' "$health" | jq -r '.data.status // empty')
version=$(printf '%s' "$health" | jq -r '.data.version // empty')
[ "$status" = UP ] || fail "the health check says '$status', not UP: $health"
if [ -n "$expected_version" ] && [ "$version" != "$expected_version" ]; then
  fail "the server is version '$version', not '$expected_version'"
fi
log "health check: UP, version ${version:-unknown}"

page=$(curl -fsS --max-time 10 "$base/") || fail "the web app didn't load"
printf '%s' "$page" | grep -q '<app-root' || fail "the web app's page has no <app-root>"
log "web app: served"

# The entrypoint hands PID 1 over to the server as USER_ID (1000 by default).
uid=$("$cli" exec "$name" stat -c %u /proc/1)
[ "$uid" = 1000 ] || fail "the server runs as user $uid, not 1000"
log "the server runs as user $uid"

errors=$("$cli" logs "$name" 2>&1 | grep -c ' ERROR ' || true)
log "ERROR lines in the startup log: $errors"

passed=true
log "passed"

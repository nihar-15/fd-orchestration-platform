#!/usr/bin/env bash
#
# Starts the Fake Bank and the Deposit Service, then waits until both are healthy.
# Works on macOS, Linux and GitHub Codespaces.
#
#   ./scripts/start-all.sh
#   BANK_PORT=18081 APP_PORT=18080 ./scripts/start-all.sh
#
# Stop them again with ./scripts/stop-all.sh
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

BANK_PORT="${BANK_PORT:-8081}"
APP_PORT="${APP_PORT:-8080}"
LOG_DIR="${LOG_DIR:-$REPO_ROOT/.run}"
STARTUP_TIMEOUT="${STARTUP_TIMEOUT:-120}"

mkdir -p "$LOG_DIR"

# 127.0.0.1 rather than "localhost" throughout: on machines where a local proxy
# owns the IPv4 loopback the two names do not reach the same process.
HOST=127.0.0.1

port_in_use() {
  if command -v lsof >/dev/null 2>&1; then
    lsof -nP -iTCP:"$1" -sTCP:LISTEN >/dev/null 2>&1
  else
    return 1
  fi
}

for port_pair in "bank:$BANK_PORT" "deposit service:$APP_PORT"; do
  name="${port_pair%%:*}"
  port="${port_pair##*:}"
  if port_in_use "$port"; then
    echo "WARNING: something is already listening on port $port (needed for the $name)."
    echo "         Override it, for example:  BANK_PORT=18081 APP_PORT=18080 $0"
  fi
done

echo "==> Building boot jars"
./gradlew --quiet :fd-bank-simulator:bootJar :fd-orchestrator-service:bootJar

# A full `gradle build` also emits a "-plain.jar" (the library jar, which the
# e2eTest source set depends on). It has no Main-Class, and it sorts BEFORE the
# executable jar, so it must be filtered out rather than picked by luck.
find_boot_jar() {
  find "$1/build/libs" -maxdepth 1 -name '*.jar' ! -name '*-plain.jar' | sort | head -1
}

BANK_JAR="$(find_boot_jar fd-bank-simulator)"
APP_JAR="$(find_boot_jar fd-orchestrator-service)"

if [[ -z "$BANK_JAR" || -z "$APP_JAR" ]]; then
  echo "ERROR: could not locate the executable jars. Try ./gradlew clean bootJar" >&2
  exit 1
fi

echo "==> Starting Fake Bank on $HOST:$BANK_PORT"
nohup java -jar "$BANK_JAR" \
  --server.port="$BANK_PORT" \
  > "$LOG_DIR/bank.log" 2>&1 &
echo $! > "$LOG_DIR/bank.pid"

echo "==> Starting Deposit Service on $HOST:$APP_PORT"
nohup java -jar "$APP_JAR" \
  --server.port="$APP_PORT" \
  --fdplatform.bank.base-url="http://$HOST:$BANK_PORT" \
  > "$LOG_DIR/orchestrator.log" 2>&1 &
echo $! > "$LOG_DIR/orchestrator.pid"

echo "==> Waiting for both services to report healthy (timeout ${STARTUP_TIMEOUT}s)"
for ((i = 1; i <= STARTUP_TIMEOUT; i++)); do
  bank_status=$(curl -s -o /dev/null -w "%{http_code}" "http://$HOST:$BANK_PORT/actuator/health" || true)
  app_status=$(curl -s -o /dev/null -w "%{http_code}" "http://$HOST:$APP_PORT/actuator/health" || true)

  if [[ "$bank_status" == "200" && "$app_status" == "200" ]]; then
    echo
    echo "Both services are up after ${i}s."
    echo "  Fake Bank       http://$HOST:$BANK_PORT      (swagger: /swagger-ui.html)"
    echo "  Deposit Service http://$HOST:$APP_PORT      (swagger: /swagger-ui.html)"
    echo "  Logs            $LOG_DIR/"
    echo
    echo "Try it:  ./scripts/smoke-test.sh"
    exit 0
  fi
  sleep 1
done

echo "ERROR: services did not become healthy in ${STARTUP_TIMEOUT}s. Check $LOG_DIR/*.log" >&2
exit 1
